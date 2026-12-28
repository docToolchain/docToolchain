// v4: Task dispatch logic for the Groovy launcher (ADR-18).
//
// Pure logic, no side effects beyond reading files and no System.exit, so it can
// be unit-tested directly (see TaskLauncherTest.groovy). The wiring — argument
// parsing, printing, exit codes, and running the resolved task — lives in the
// thin scripts/Launcher.groovy (IOSP: this is the Operation, that is the
// Integration).
//
// Resolution mirrors ADR-16: a project-local task (a *.groovy with the // @task
// marker, ADR-14) is preferred over the installed one; a same-named installed
// task makes it an override, otherwise it is a custom task.
class TaskLauncher {

    /** Installed scripts directory (holds the shipped tasks and lib/). */
    String scriptsHome
    /** Project root; project tasks are resolved relative to it. */
    String docDir = '.'
    /** Project scripts directory name (relative to docDir, or absolute). */
    String projectScriptsDirName = 'scripts'

    File installedDir() { new File(scriptsHome) }

    File projectDir() {
        def name = projectScriptsDirName ?: 'scripts'
        new File(name).isAbsolute() ? new File(name) : new File(docDir ?: '.', name)
    }

    /** A file is a runnable task iff it carries // @task in its first 5 lines. */
    static boolean isTask(File f) {
        if (f == null || !f.isFile()) return false
        f.withReader { r -> (1..5).any { (r.readLine() ?: '').contains('// @task') } }
    }

    /** Task names accepted by the wrapper: letter first, then letters, digits, _ or -. */
    static boolean isValidTaskName(String name) {
        name != null && name ==~ /[a-zA-Z][a-zA-Z0-9_-]*/
    }

    /**
     * Positional-argument declaration from a task's header (first 5 lines):
     * 'required' for `// @args required`, 'optional' for `// @args` (or
     * `// @args optional`), null when the task declares no positional argument.
     */
    static String argMode(File f) {
        if (f == null || !f.isFile()) return null
        def lines = []
        f.withReader { r ->
            5.times {
                def line = r.readLine()
                if (line != null) lines << line
            }
        }
        if (!lines.any { it.contains('// @task') }) return null
        def decl = lines.find { it.contains('// @args') }
        if (decl == null) return null
        def rest = decl.substring(decl.indexOf('// @args') + '// @args'.length()).trim().toLowerCase()
        rest.startsWith('required') ? 'required' : 'optional'
    }

    String argModeFor(String task) {
        if (!isValidTaskName(task)) return null
        def res = resolve(task)
        argMode(res.script as File)
    }

    File projectTaskScript(String task) {
        if (!isValidTaskName(task)) return null
        def f = new File(projectDir(), "${task}.groovy")
        isTask(f) ? f : null
    }

    File installedTaskScript(String task) {
        if (!isValidTaskName(task)) return null
        def f = new File(installedDir(), "${task}.groovy")
        isTask(f) ? f : null
    }

    // Display helpers: build shown paths via File so separators are normalized
    // across platforms (relevant once the Windows wrappers use this launcher) and
    // absolute / trailing-separator values render sanely.
    private String taskDisplayPath(String name) {
        new File(projectScriptsDirName ?: 'scripts', "${name}.groovy").path
    }
    private String dirDisplay() {
        new File(projectScriptsDirName ?: 'scripts').path + File.separator
    }

    private List<String> markedTaskNames(File dir) {
        def files = dir?.isDirectory() ? dir.listFiles({ d, n -> n.endsWith('.groovy') } as FilenameFilter) : null
        ((files ?: []) as List).findAll { isTask(it) }.collect { it.name - '.groovy' }.sort()
    }

    List<String> installedTaskNames() { markedTaskNames(installedDir()) }
    List<String> projectTaskNames() { markedTaskNames(projectDir()) }

    /**
     * Resolve which script to run for a task name.
     * @return a map: [script: File|null, kind: 'override'|'custom'|'installed'|null, note: String|null]
     */
    Map resolve(String task) {
        def proj = projectTaskScript(task)
        if (proj) {
            def shown = taskDisplayPath(task)
            if (installedTaskScript(task)) {
                return [script: proj, kind: 'override',
                        note: "Note: running project-local override of task '${task}' from " +
                              "'${shown}' (shadows the installed task)."]
            }
            return [script: proj, kind: 'custom',
                    note: "Note: running project-local custom task '${task}' from '${shown}'."]
        }
        def inst = installedTaskScript(task)
        if (inst) return [script: inst, kind: 'installed', note: null]
        return [script: null, kind: null, note: null]
    }

    /** Render the `dtcw tasks` listing (installed + override annotations + custom). */
    String renderTaskList() {
        def installed = installedTaskNames()
        def project = projectTaskNames()
        def sb = new StringBuilder()
        sb << '\n' << 'Available tasks:\n' << '\n'
        installed.each { name ->
            if (project.contains(name)) {
                sb << "  ${name} (overridden by ${taskDisplayPath(name)})\n"
            } else {
                sb << "  ${name}\n"
            }
        }
        def customOnly = project.findAll { !installed.contains(it) }
        if (customOnly) {
            sb << '\n' << "Project-local custom tasks (${dirDisplay()}):\n" << '\n'
            customOnly.each { sb << "  ${it}\n" }
        }
        sb << '\n' << 'Usage: ./dtcw [environment] <task>\n' << '\n'
        sb.toString()
    }

    /**
     * Split the raw CLI arguments into ordered task invocations, each a map
     * [task: String, args: List<String>].
     *
     * A token that names a runnable task starts the next invocation. Tokens
     * that do not name a task — and options starting with '-' — are arguments
     * of the current task. A task that declares a positional argument
     * (`// @args required` / `// @args [optional]` in its header) consumes its
     * first non-option token as that argument: 'required' even when the token
     * names another task (so `copyTask generateHTML` keeps working), 'optional'
     * only when it does not name a task (so `createTask generateHTML` runs both).
     */
    List<Map> parseInvocations(List<String> argv) {
        if (!argv) return []
        def invocations = []
        Map<String, String> modeCache = [:]
        def modeOf = { String name ->
            if (!modeCache.containsKey(name)) modeCache[name] = argModeFor(name)
            modeCache[name]
        }
        def current = [task: argv[0], args: []]
        invocations << current
        String mode = modeOf(argv[0])
        boolean positionalFilled = false
        for (int i = 1; i < argv.size(); i++) {
            String token = argv[i]
            if (token == null) continue
            boolean option = token.startsWith('-')
            boolean taskToken = isValidTaskName(token) && resolve(token).script != null
            boolean ownArg
            if (!positionalFilled && mode == 'required') {
                ownArg = true
            } else if (taskToken) {
                ownArg = false
            } else {
                ownArg = true
            }
            if (ownArg) {
                current.args << token
                if (!option) positionalFilled = true
            } else {
                current = [task: token, args: []]
                invocations << current
                mode = modeOf(token)
                positionalFilled = false
            }
        }
        return invocations
    }

    /** Near-name suggestions for an unknown task (substring match, both directions). */
    List<String> suggestions(String task) {
        def t = (task ?: '').toLowerCase()
        (installedTaskNames() + projectTaskNames()).unique().findAll { n ->
            def ln = n.toLowerCase()
            ln.contains(t) || (t && t.contains(ln))
        }.sort()
    }
}
