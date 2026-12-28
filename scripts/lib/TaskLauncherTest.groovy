// v4: Self-contained test for TaskLauncher (runs without Spock/JUnit).
// Usage: groovy scripts/lib/TaskLauncherTest.groovy
//
// Mirrors the lightweight test style of DtcConfigTest.groovy: parse the class
// under test, exercise it against a temp filesystem, print PASS/FAIL, and exit
// non-zero if anything fails.

def findRepoRoot = {
    def configured = System.getProperty('dtc.repoRoot')
    if (configured) return new File(configured).absoluteFile
    def dir = new File('.').canonicalFile
    while (dir != null) {
        if (new File(dir, 'scripts/Launcher.groovy').isFile()) return dir
        dir = dir.parentFile
    }
    new File('.').absoluteFile
}
def repoRoot = findRepoRoot()
def TaskLauncher = new GroovyClassLoader(this.class.classLoader)
        .parseClass(new File(repoRoot, 'scripts/lib/TaskLauncher.groovy'))

int passed = 0
int failed = 0
def check = { String name, boolean ok ->
    if (ok) { println "  PASS: ${name}"; passed++ }
    else    { println "  FAIL: ${name}"; failed++ }
}

// --- Fixture: an installed scripts dir and a project scripts dir -------------
def tmp = File.createTempDir('tasklauncher-test', '')
def installed = new File(tmp, 'install/scripts'); installed.mkdirs()
def project = new File(tmp, 'project/myscripts'); project.mkdirs()

def marked = { File dir, String name -> new File(dir, "${name}.groovy").text = "// @task\nprintln 'x'\n" }
def markedWithArgs = { File dir, String name, String mode ->
    new File(dir, "${name}.groovy").text = "// @task\n// @args ${mode}\nprintln 'x'\n"
}
def helper = { File dir, String name -> new File(dir, "${name}.groovy").text = "// just a helper\nclass Foo {}\n" }

// installed: real tasks + one non-task helper sharing a name with a project task
marked(installed, 'generateHTML')
marked(installed, 'generatePDF')
marked(installed, 'generateSite')
markedWithArgs(installed, 'copyTask', 'required')
markedWithArgs(installed, 'createTask', 'optional')
markedWithArgs(installed, 'downloadTemplate', 'optional')
helper(installed, 'asciidoctorExtensions')
// installed dispatcher itself must never be listed (no marker)
helper(installed, 'Launcher')

// project: one custom, one override (same name as installed task),
// one custom colliding with a non-task installed helper, one unmarked helper
marked(project, 'exportNotion')
marked(project, 'generateHTML')
marked(project, 'asciidoctorExtensions')
helper(project, 'justAHelper')

def launcher = TaskLauncher.newInstance()
launcher.scriptsHome = installed.absolutePath
launcher.docDir = new File(tmp, 'project').absolutePath
launcher.projectScriptsDirName = 'myscripts'

// --- isTask ------------------------------------------------------------------
check('marked file is a task', TaskLauncher.isTask(new File(installed, 'generateHTML.groovy')))
check('unmarked helper is not a task', !TaskLauncher.isTask(new File(installed, 'asciidoctorExtensions.groovy')))
check('missing file is not a task', !TaskLauncher.isTask(new File(installed, 'nope.groovy')))
// Regression: the real dispatcher must never be detected as a task — its own
// comments must not contain the marker string within the first 5 lines.
def realLauncher = new File(repoRoot, 'scripts/Launcher.groovy')
if (realLauncher.isFile()) {
    check('the real Launcher.groovy is not a task', !TaskLauncher.isTask(realLauncher))
}

// --- resolve -----------------------------------------------------------------
def rCustom = launcher.resolve('exportNotion')
check('custom task resolves to project script', rCustom.script == new File(project, 'exportNotion.groovy'))
check('custom task kind is custom', rCustom.kind == 'custom')
check('custom note mentions custom task', rCustom.note?.contains("custom task 'exportNotion'"))

def rOverride = launcher.resolve('generateHTML')
check('override resolves to project script', rOverride.script == new File(project, 'generateHTML.groovy'))
check('override kind is override', rOverride.kind == 'override')
check('override note mentions shadows', rOverride.note?.contains('shadows the installed task'))

def rInstalled = launcher.resolve('generatePDF')
check('installed task resolves to installed script', rInstalled.script == new File(installed, 'generatePDF.groovy'))
check('installed kind is installed', rInstalled.kind == 'installed')
check('installed note is null', rInstalled.note == null)

// project task colliding with a NON-task installed helper => custom, not override
def rCollision = launcher.resolve('asciidoctorExtensions')
check('collision with non-task helper is custom', rCollision.kind == 'custom')

def rUnknown = launcher.resolve('doesNotExist')
check('unknown task resolves to null', rUnknown.script == null && rUnknown.kind == null)

[new File(tmp, 'project/evil.groovy'), new File(tmp, 'install/evil.groovy')].each {
    it.text = "// @task\nprintln 'evil'\n"
}
check('resolve rejects task names with path separators', launcher.resolve('../evil').script == null)

// --- argument metadata -------------------------------------------------------
check('required positional arg mode is detected',
        TaskLauncher.argMode(new File(installed, 'copyTask.groovy')) == 'required')
check('optional positional arg mode is detected',
        TaskLauncher.argMode(new File(installed, 'createTask.groovy')) == 'optional')
check('plain task has no arg mode', TaskLauncher.argMode(new File(installed, 'generateHTML.groovy')) == null)
check('helper has no arg mode', TaskLauncher.argMode(new File(installed, 'asciidoctorExtensions.groovy')) == null)

// --- real task scripts: header markers and exit behavior stay chain-safe ----
def realScriptsDir = new File(repoRoot, 'scripts')
if (realScriptsDir.isDirectory()) {
    def realTasks = realScriptsDir.listFiles().findAll {
        it.isFile() && it.name.endsWith('.groovy') && TaskLauncher.isTask(it)
    }
    def actualModes = realTasks.collectEntries { [(it.name - '.groovy'): TaskLauncher.argMode(it)] }
    def expectedModes = [copyTask: 'required', copyThemes: 'required',
                         createTask: 'optional', downloadTemplate: 'optional', generateCICD: 'optional']
    check('real task scripts are discovered', realTasks.size() >= 10)
    check('real task header @args markers match parser expectations',
            actualModes.findAll { k, v -> v != null } == expectedModes)
    def callsExitZero = realTasks.findAll { f ->
        f.readLines().any { line ->
            def code = line.replaceFirst(/\/\/.*$/, '')
            code =~ /System\.exit\s*\(?\s*0\s*\)?/
        }
    }.collect { it.name }
    check("no real task calls System.exit(0) (found: ${callsExitZero})", callsExitZero.isEmpty())
}

// --- parseInvocations --------------------------------------------------------
def inv = launcher.parseInvocations(['generateHTML', 'generatePDF'])
check('two built-in tasks become two invocations',
        inv.collect { it.task } == ['generateHTML', 'generatePDF'])
check('chained no-arg tasks carry no args', inv.every { it.args.isEmpty() })

inv = launcher.parseInvocations(['exportNotion', 'generateHTML'])
check('custom then built-in task resolve in order',
        inv.collect { it.task } == ['exportNotion', 'generateHTML'])

inv = launcher.parseInvocations(['generateHTML', 'extraArg'])
check('non-task token stays an argument of the current task',
        inv.size() == 1 && inv[0].task == 'generateHTML' && inv[0].args == ['extraArg'])

inv = launcher.parseInvocations(['copyTask', 'generateHTML'])
check('required positional arg may name a task',
        inv.size() == 1 && inv[0].task == 'copyTask' && inv[0].args == ['generateHTML'])

inv = launcher.parseInvocations(['copyTask', 'generateHTML', 'generatePDF'])
check('task after a filled required positional slot starts a new invocation',
        inv.collect { it.task } == ['copyTask', 'generatePDF'] && inv[0].args == ['generateHTML'])

inv = launcher.parseInvocations(['createTask', 'myFoo'])
check('optional positional arg is passed to its task',
        inv.size() == 1 && inv[0].task == 'createTask' && inv[0].args == ['myFoo'])

inv = launcher.parseInvocations(['createTask', 'generateHTML'])
check('known task after an optional-arg task starts a new invocation',
        inv.collect { it.task } == ['createTask', 'generateHTML'] && inv[0].args.isEmpty())

inv = launcher.parseInvocations(['downloadTemplate', '--lang=DE', 'generateSite'])
check('option does not consume the optional positional slot',
        inv.collect { it.task } == ['downloadTemplate', 'generateSite'] && inv[0].args == ['--lang=DE'])

inv = launcher.parseInvocations(['downloadTemplate', 'arc42', 'generateSite'])
check('optional positional arg followed by another task',
        inv.collect { it.task } == ['downloadTemplate', 'generateSite'] && inv[0].args == ['arc42'])

inv = launcher.parseInvocations(['generateSite', '../notATask', 'generatePDF'])
check('invalid task name is treated as an argument, not resolved as a path',
        inv.collect { it.task } == ['generateSite', 'generatePDF'] && inv[0].args == ['../notATask'])

// --- listing -----------------------------------------------------------------
def list = launcher.renderTaskList()
check('list shows Available tasks header', list.contains('Available tasks:'))
check('list shows installed task', list.contains('  generatePDF'))
check('list flags override', list.contains('generateHTML (overridden by myscripts/generateHTML.groovy)'))
check('list has custom-tasks section', list.contains('Project-local custom tasks (myscripts/):'))
check('list shows custom task', (list =~ /(?m)^  exportNotion$/).find())
check('list does not show non-task installed helper as installed', !(list =~ /(?m)^  asciidoctorExtensions \(/).find() )
check('list does not show the Launcher dispatcher', !list.contains('  Launcher'))

// --- suggestions -------------------------------------------------------------
def sugg = launcher.suggestions('generate')
check('suggestions match by substring', sugg.contains('generateHTML') && sugg.contains('generatePDF'))

println ""
println "TaskLauncher: ${passed} passed, ${failed} failed"
if (failed > 0) System.exit 1
