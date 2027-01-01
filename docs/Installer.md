# Installer descriptor

The installer descriptor (`installer.json`) is a file of a [template](./UserDefinedLanguageServerTemplate.md), and the
JSON of the [`Installer` tab](./UserDefinedLanguageServer.md#installer-tab) of a language server, used to:

* `check` the current installation,
* `run` the installation of the LSP/DAP server,
* and optionally `configure` the start command once installation is complete.

It is used:

* at the first start of a language server created with it, and before the first debug session of a debug adapter
  created with it in each IDE session: LSP4IJ runs the `check`, and the `run` if the check fails,
* when the user installs or reinstalls the server, or runs the installer from its `Installer` tab.

See [When the installer runs](#when-the-installer-runs).

You can find a sample in the [rust-analyzer installer tab](./images/user-defined-ls/rust-analyzer/installation_tab.png).

The `Installer` tab, and the editor of any file named `installer.json`, complete and validate the JSON with the
[schema](../src/main/resources/jsonSchema/installerSettings.schema.json) of this format: its keys, the tasks of LSP4IJ
and their keys, and the values by OS and architecture. A task of a type which a plugin adds is accepted with any keys.
Since LSP4IJ 0.31.2: the schema of an earlier version describes an older format, with `steps`, which LSP4IJ doesn't
read.

It should follow this structure:

```json5
{
  "id": "...",
  "name": "...",
  "executeOnStartServer": false,
  "properties": {
    // Declare values that the tasks take as ${name}...
  },
  "check": {
    // Declare tasks to check the installation...
  },
  "run": {
    // Declare tasks to run the installation...
  }
}
```

| Key                    | Value                                                                                                                                                           | Default                                                     |
|------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------|
| `id`                   | the name of the folder where the installer installs its server, `${serverDist}`, unless it declares `serverDist`, see [Properties](#properties) | none: no `${serverDist}` unless the installer declares it |
| `name`                 | the name of the installation, in its console and its notifications, as "Installation of `name` (language server) completed successfully." or "`name` (language server) is installed." after a check | `Untitled`                                                  |
| `executeOnStartServer` | `true` checks the installation at the first start of the language server in each IDE session, not only at its first start ever                                  | `false`                                                     |
| `properties`           | strings, numbers or booleans, which the tasks take as `${name}`, see [Properties](#properties)                                                                  | none                                                        |
| `check`                | the task which checks that the server is installed                                                                                                              | none: the server counts as installed when it starts         |
| `run`                  | the task which installs the server                                                                                                                              | none                                                        |
| `start`                | the task which runs before each start of the server, in the directory where it starts, see [Before each start](#before-each-start). Since LSP4IJ 0.30.3 | none |
| `minLsp4ijVersion`     | the earliest version of LSP4IJ which runs the installer, as `"0.31.0"`, see [A minimum version of LSP4IJ](#a-minimum-version-of-lsp4ij)                          | none: every version runs the installer                      |
| `scope`                | `"global"` for an installer which installs the server into your own environment outside LSP4IJ, as with `go install`: LSP4IJ asks before it installs the server by itself, see [Installers which install outside LSP4IJ](#installers-which-install-outside-lsp4ij) | `"lsp4ij"`: the installer installs without asking |

`check`, `run` and `start` define starting [tasks](#task-descriptor), which can trigger other tasks using the `onFail` or `onSuccess` keys.

LSP4IJ provides built-in tasks:

* [showMessage](#task-showmessage) to show a notification, as when a tool that the server needs is missing,
* [exec](#task-exec) to execute a command (e.g., `npm install typescript-language-server`),
* [checkRuntime](#task-checkruntime) to check that a runtime which the server needs, as Node.js, runs where the server
  starts,
* [initialize](#task-initialize) to check that the server starts and answers the `initialize` request,
* [fileExists](#task-fileexists) to check that a file, as the installed server, exists,
* [download](#task-download) to retrieve a server from a given URL,
* [configureServer](#task-configureserver) to set the launch command based on the downloaded files,
* [replaceTemplateCommand](#task-replacetemplatecommand) to set the launch command while the server still has the
  command of its template,
* [setInput](#task-setinput) to set an input of the launch command, which it takes as `${input:id}`, instead of the
  whole command,
* [textMateBundle](#task-textmatebundle) to install the TextMate grammars for the colors of the files.

LSP4IJ runs installers since 0.14.0, with almost all of their tasks and keys. `fileExists` works since 0.30.0,
`initialize`, `replaceTemplateCommand` and a few keys since 0.30.2, and `setInput` since 0.30.3: see
[Compatibility with earlier versions of LSP4IJ](#compatibility-with-earlier-versions-of-lsp4ij) for what an earlier
version does with them.

To define custom tasks, you can contribute to the extension point `com.redhat.devtools.lsp4ij.installerTaskFactory`.

## Task descriptor

Typical task structure:

```json5
{
  "id": "...",
  "name": "...",
  // custom keys depending on task type
  "onFail": {
    // Task to execute on failure
  },
  "onSuccess": {
    // Task to execute on success
  }
}
```

These keys go inside the type of the task: a task is an object with one key, its type, such as `exec`, whose value
holds the keys of the task, as in this step of the check of the Go language server:

```json
{
  "exec": {
    "name": "Check Go runtime",
    "command": {
      "windows": "where go",
      "default": "which go"
    }
  }
}
```

LSP4IJ takes the first key of the object as the type of the task, and ignores the other keys next to it, so `onFail`
and `onSuccess` go inside the task, next to its `name`. A task of a type which no task factory registers is ignored, as
if the installer didn't have it.

* `name`: the name of the step, which the console of the installation shows as `- Step: <name>`.
* `id`: not used by the tasks of LSP4IJ.
* `onSuccess`: the task which runs when this one succeeds. This task then succeeds or fails as that one does.
* `onFail`: the task which runs when this one fails. This task then succeeds or fails as that one does, so an `onFail`
  can make up for what failed: the check of the Go language server tries the current command, and when it fails,
  checks that `go` is installed and tries the command again, or [shows a message](#task-showmessage) if `go` is missing.

To add a type of task, register an `InstallerTaskFactory`, such as a subclass of `InstallerTaskFactoryBase`, which
reads `id`, `name`, `onFail` and `onSuccess` for it. Its `type` is the key of the task in `installer.json`:

```xml
<extensions defaultExtensionNs="com.redhat.devtools.lsp4ij">
  <installerTaskFactory type="myTask"
                        factoryClass="my.plugin.MyTaskFactory"/>
</extensions>
```

## Properties

The tasks take these values as `${name}`:

| Property                                  | Value                                                                                                                                  |
|-------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| `${server.command}`                       | the command of the language server or debug adapter when the installation starts, but not in the `Installer` tab of a debug session   |
| `${server.command.program}`               | the program of `${server.command}`: its first argument, without its quotes, as `node` or the path of a `node`. Since LSP4IJ 0.30.3 |
| `${server.workingDir}`                    | in a [`start`](#before-each-start), the directory where the server starts. Since LSP4IJ 0.30.3 |
| `${serverDist}`                           | the folder where the installer installs its server: `$USER_HOME$/.lsp4ij/lsp/<id>` for a language server and `$USER_HOME$/.lsp4ij/dap/<id>` for a debug adapter, where `<id>` is the `id` of the installer, such as `$USER_HOME$/.lsp4ij/lsp/clojure-lsp` for the clojure-lsp installer. An installer which declares `serverDist` in its `properties` gets its own value. An installer without an `id`, or whose `id` doesn't start with a letter, a digit or `_` followed only by letters, digits, `_`, `.` and `-`, as `my server`, `.server` or `../server`, gets none. So does one whose `id` ends with `.`, as `my-server.`, or is a name which Windows reserves, also with an extension, as `con`, `nul` or `nul.server`, on every system, as Windows can't make such a folder of its own (since LSP4IJ 0.31.2). The installer of a language server or a debug adapter that a plugin declares gets the default only when the plugin loads it with `ServerInstallerManager.getInstance().loadInstaller(json, ServerKind.LANGUAGE_SERVER)`, or `ServerKind.DEBUG_ADAPTER`. Since LSP4IJ 0.31.1 |
| the `properties` of the installer         | each value as written, such as `${myDir}` for `"myDir": "$USER_HOME$/my-server"`                                                      |
| `${output.dir}` and `${output.file.name}` | where a [download](#task-download) put the server, for the tasks that run after it                                                    |

LSP4IJ replaces them in the `workingDir` of an `exec` and of a `checkRuntime`, the `output.dir` of a `download`, the
`file` of a `fileExists`, the `command` of a `configureServer`, the values of a `setInput`, and, since LSP4IJ 0.30.3, each argument of the `command` of an `exec` and of
a `checkRuntime`. An earlier version replaces only `${server.command}` there, and only when it is the whole command, as in
`"command": "${server.command}"`, which still gives the command of the server split into its arguments. A property is replaced with its value as written: its macros, such as
`$USER_HOME$`, are expanded where the value is used. The value can have other properties, as `"myDir": "${serverDist}/bin"`,
since LSP4IJ 0.31.2: an earlier version replaces them or not, depending on their names. A property whose value leads
back to itself, as `"serverDist": "${serverDist}/v2"`, isn't replaced: an installer which declares `serverDist` has no
default of it.

Since LSP4IJ 0.31.2, a task which takes a property that the installer doesn't have fails, and the console names the
property and why it isn't replaced, as does the notification for a `download`, a `configureServer` or a `checkRuntime`,
and for a `fileExists` of a `start`:

* In a path, the `workingDir` of an `exec` or a `checkRuntime`, the `output.dir` of a `download` and the `file` of a
  `fileExists`, any `${name}` which isn't replaced is an error, as a mistyped `${serverDst}`, or `${serverDist}` in an
  installer without an `id`. So is a `${name` without its `}`, as in `${serverDist/bin`. An environment variable, as
  `${HOME}`, is one too, as LSP4IJ doesn't replace it there: use `$USER_HOME$`. LSP4IJ 0.31.1 and earlier take it as
  the name of a folder: a `download` or an `exec` creates it, or fails, as in `/` for an IDE started from the Dock, and
  a `fileExists` looks for the file in it.
* In the `command` of an `exec`, a `checkRuntime`, a `configureServer` or a `replaceTemplateCommand`, only
  `${serverDist}` and the names which start with `server.`, `runtime.` or `output.` are errors, and in the last two also
  a `${check.file}` that no `fileExists` found a file for. Other text in `${}` is the command's, as an environment
  variable, or, in the command of the server, is replaced later, as `${port}` and `${input:id}`, so a mistyped
  `${serverDst}` isn't found there. LSP4IJ 0.31.1 and earlier give the command the property as it is, except a
  `checkRuntime`, which refuses these names other than `${serverDist}`.

The values of a `setInput` aren't checked: the input gets a property which the installer doesn't have as it is.

Use `${serverDist}` for the folder of the server, rather than a folder of `$USER_HOME$/.lsp4ij` that you write: an
installer copied from another one then installs its server into the folder of its own `id`, and not into the folder of
the server it was copied from.

## When the installer runs

A language server created with an installer, from a template or with the JSON of its `Installer` tab, checks its
installation at its first start, as when a file that it serves is opened:

1. LSP4IJ runs the `check` in the background, with a progress bar in the status bar.
2. If the check fails, LSP4IJ runs the `run`, and a notification says whether the installation completed successfully
   or failed. An installer with `"scope": "global"` asks first, see
   [Installers which install outside LSP4IJ](#installers-which-install-outside-lsp4ij).
3. LSP4IJ then starts the language server, also when the `run` failed, but not when you answered *Not now* to an
   installer with `"scope": "global"`.

LSP4IJ keeps in the settings of the language server that this first check ran, so that the later starts don't check
again, also after a restart of the IDE. An installation which failed, or whose `run` failed, isn't kept: the first start
of the language server in the next IDE session checks again, and installs the server if the check fails. One that the
user cancelled is kept, so that the installer doesn't run again by itself. With `"executeOnStartServer": true`, the
installation is checked at the first start of the language server in each IDE session. The bundled installers have
`false`.

The installer also runs on request:

* `Install if Needed`, in the context menu of the language server in the Language Servers view of the LSP console, or in the toolbar and context menu of `Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers`,
  runs the `check`, and the `run` if the check fails.
* `Reinstall`, in the same menus, runs the `run` without the `check`, as to get the latest version. On the settings page, both actions are available once pending edits to the selected server are applied.
* The links of the `Installer` tab of a debug session, or of a debug adapter in the settings, run the JSON of the tab: `Check Installation` the `check`,
  `Run Installation` the `run`, and `Check / Run Installation` the `check` and then the `run`, also when the check
  passes. A notification says how it ended: `Check Installation` installs nothing, and says that the server is installed
  or that its check failed. A link whose task the installer doesn't have runs nothing, and says that there is nothing to
  check or to install. A JSON which is empty, isn't valid or isn't an object runs nothing either, and the console of the
  tab and a notification say what is wrong with it. The `Installer` tab of a language server has
  no links since LSP4IJ 0.31.3: the LSP console had them before.

An installer without a `check` counts as installed, at the start of the language server and with `Install if Needed`,
so only `Reinstall`, `Run Installation` and `Check / Run Installation` run its `run`.

`Install if Needed` and `Reinstall` stop the language server, and start it again after the installation if it ran. A
language server with [several instances](./UserDefinedLanguageServer.md#several-language-server-instances) has one
installer for all of them.

Since LSP4IJ 0.31.2, LSP4IJ keeps the release that a [GitHub](#github-asset-download) or
[Maven](#maven-artifact-download) download installed, the tag of the GitHub release or the Maven version, and says when
a newer one is available: at most once a day, when the language server or a debug session starts, it looks up the latest
release again in the background, without downloading it. A newer release shows as `Update available: 0.17.1` on the
language server in the Language Servers view of the LSP console, with the installed release in its tooltip, and as
`Update available: 0.17.1 (installed: 0.17.0)` in the `Installer` tab of a debug session, with a
`Reinstall` link, which runs the `run` of the tab, as `Run Installation` does; `Reinstall` in the menus installs it too.
A download of a fixed `url`, as a version or a snapshot, and one which fell back to its `url` keep no release, and show
no update. The check uses the GitHub API as the installation does, with the [token](#github-token) when one is set, one
request a day for each download, and says nothing when the API gives no release, as when its [rate
limit](#github-api-rate-limit) is reached. The releases are kept for the IDE, in `lsp4ij-installed-releases.xml` of its
options, and don't roam to another computer.

A debug adapter checks its installation before its first debug session in each IDE session, whatever
`executeOnStartServer` says: a console, `DAP Debugger (initializing)`, shows the `check`, and the `run` if the check
fails, and the debug session then starts. When the `run` fails, as when a download fails, the debug session still
starts, as a language server does. Since LSP4IJ 0.30.3, the next debug run then checks the installation again, and runs
the `run` again if the check fails, instead of only in the next IDE session. A language server checks again at its
first start in the next IDE session, as above, or with `Install if Needed`: the checks of the files that it serves
don't run a failed installer again for each file. Since LSP4IJ 0.30.3 too, a `run` which fails at a
[showMessage](#task-showmessage) without `actions`, which says what is missing, as a tool that the debug adapter needs,
doesn't start the debug session: the debug adapter isn't installed, and the next debug session
checks the installation again. The `Installer` tab of the debug session has the links above,
and, since LSP4IJ 0.30.2, its console shows the `check` from the start of the session, and the `run` if the check
failed, until a link runs the installer again. Since LSP4IJ 0.30.2, the installer of a debug adapter runs for the project of the run
configuration, so an `exec` task without `workingDir` runs in the directory of the project, and gets the tools that the
project selects, as with mise or asdf. The one of a language server does so since LSP4IJ 0.31.3. An earlier version runs
it in the directory of the IDE, as `/` for an IDE started from the Dock.

Since LSP4IJ 0.30.2, the notification which says that an installation failed has *View logs*, which shows the IDE's
log, with each step of the installation (see below), in the file manager of the system, when it has one. For a debug
adapter which a debug session installs, it also has `Show Installer Tab`, which shows the `Installer` tab of the session.
Since LSP4IJ 0.31.2, the notification which says how the installation of a language server ended, whether it failed or
not, has `Show Installer Output`, after the links of its message, if any, and before *View logs*. It shows what the installation printed, as each step and the output of its
commands, as which version `npm install` installed, in a window over the one it was started from, which stays usable.
After `Install if Needed` or `Reinstall` in `Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers`, it is a
link of the balloon of the page, which still fades after a success, and the window opens over the Settings dialog,
which hides the LSP console. The LSP
console has the output of an installation only once it shows the language server, while the window has it in any case.

![The window of Show Installer Output, with what the first installation of the TypeScript language server with Reinstall printed](./images/user-defined-ls/InstallerOutput.png)

The IDE's log, `idea.log` (*Help | Show Log in Finder*, *Explorer* or *Files*), has what an installer does, also when no
console shows it, as when the installer runs at the start of a language server whose console was never opened: the
start and the result of the installation and of each step, and the errors as warnings. Since LSP4IJ 0.30.2, it also has
for each `exec` task, whether it succeeds or fails, a line with its exit code, the directory it ran in and its command,
then the `PATH` in which LSP4IJ looked the command up; for an `exec` task which fails, also its standard output and its
standard error, of which a long one keeps its first and its last 2,000 characters (4,000 in all: set the environment
variable `LSP4IJ_INSTALLER_LOG_MAX_LENGTH`, or the system property `lsp4ij.installer.log.maxLength` in
*Help | Edit Custom Properties*, to another number of characters, which the IDE reads at its first installation); and a line which says what a
`fileExists`, `configureServer`, `replaceTemplateCommand` or `initialize` task found or did. The output of an `exec` task
which succeeds stays out of the default log, since it can hold a secret that LSP4IJ doesn't recognise. With
`#com.redhat.devtools.lsp4ij.installation` in *Help | Diagnostic Tools | Debug Log Settings*, the log also has the rest
of what the console shows, as the commands of the `exec` tasks and their whole output, line by line. The log has
`<redacted>` instead of a value which can be a secret, as a token, an `Authorization` header or the password of a URL.

### Before each start

Since LSP4IJ 0.30.3, an installer can have a `start`: a task which runs before each start of the server, as each debug
session of a debug adapter, or each start of the process of a language server, once the installation is checked. It runs
in the directory where the server starts, `${server.workingDir}`: for a debug adapter, the working directory of the run
configuration, or else the directory of its file, or else the directory of the project; for a language server, its
working directory, or else the root of its instance, or the directory of the project. A debug adapter whose directory
isn't on disk, or a language server without a working directory whose root isn't, starts in the IDE's working
directory, and its `start` runs there too. A language server whose working directory doesn't exist isn't checked: its
start says that the directory doesn't exist. Its commands run in the environment of the server: the environment
variables of the debug adapter, or of the language server, over those of the IDE.
`${server.command}` is the command which starts the server, and `${server.command.program}` its program. A debug session
starts the command which its `start` checked, with the environment variables which it checked, also when the settings
of the debug adapter get others while the check runs, as a language server does. Since the start waits for it, an [exec](#task-exec) of a `start` without a `timeout` stops after 30
seconds, and fails, and cancelling the check of a debug session stops its command.

A `start` checks what the server needs where it starts, as the runtime which runs it, with a
[checkRuntime](#task-checkruntime). With a version manager such as [mise](https://mise.jdx.dev/) or
[asdf](https://asdf-vm.com/), the runtime of a directory can be another one than that of the directory of the project,
where the `check` and the `run` run, or none at all: their shims, which `which node` finds, run the version that the
directory sets, and fail in a directory which sets none.

A debug session which attaches to a debug adapter that runs already, without starting it, isn't checked. When the
`start` fails, the server doesn't start: a debug session says why in a balloon, and doesn't start, without a
second balloon; a language server shows it in the notification which says that it can't start, which a failed start
again doesn't show anew, and which keeps its actions when the failed starts disable the language server. The tasks of a
`start` which fails say why: a `checkRuntime` gives a message which says why its command failed, with the end of its
output, a `showMessage` gives its message, without its `actions`, which a start doesn't offer, and any other task which
fails gives one which says that the check before the start failed, whose output is in the console of the installer and
in the IDE's log. A language server which runs already, which LSP4IJ only connects to, isn't checked.

The `start` of the bundled installers of the servers which need such a runtime checks it: Node.js for the npm language
servers and vscode-js-debug, and Java, .NET, Erlang/OTP, Dart, Go, Ruby, Swift and Python for the others. The launchers
of jdt-ls and Metals choose their Java with `JAVA_HOME`, which a check of the `java` of the PATH can't follow: jdt-ls
checks Python only, which its launcher needs, and Metals nothing.

### Installers which install outside LSP4IJ

Most installers install their server for LSP4IJ alone, as into `~/.lsp4ij`. Some change your own environment: those of
the templates `gopls` and `jq-lsp`, and of the debug adapter `go-delve`, run `go install`, which puts the server in the
`bin` folder of your Go path; those of `ruby-lsp` and of the debug adapter `ruby-rdbg` run `gem install`, into your Ruby;
and the one of the debug adapter `python-debugpy` runs `pip install`, into the first Python on the `PATH`. Such an
installer says so with `"scope": "global"`:

```json
{
  "name": "Ruby LSP",
  "scope": "global",
  "check": {},
  "run": {}
}
```

Since LSP4IJ 0.30.3, before an installer with `"scope": "global"` installs its server by itself, once its `check` found
the server not installed, LSP4IJ asks, with a notification which names the commands of the `exec` tasks of its `run`,
such as *Install Ruby LSP (language server)?*, with *Its installer runs `gem install ruby-lsp`, which installs it outside LSP4IJ, into
your own environment.*:

* *Install* runs the `run`, as without the question.
* *Not now*, or closing the notification, doesn't install the server:
  * a language server doesn't start. The *Cannot start server* notification and the LSP console say that it isn't
    installed, and how to install it: *Install if Needed*, in its menu in the LSP console, installs it without asking,
    and starts it, and a restart of the language server asks again, as its first start in the next IDE session does.
    Until then, the files that it serves don't ask again;
  * a debug session doesn't start. The next debug run asks again.
* *Edit Settings...* opens the settings with the server selected, as to see the whole installer, or to set the command of a
  server which is installed already, and leaves the question open (since LSP4IJ 0.31.3). The *Cannot start server*
  notification has it too.

A change of the command, the environment or the installer in the settings answers the question if the `check` passes
with it: the language server then starts, as does the debug configuration whose run asked. Otherwise LSP4IJ asks again,
with the commands of the installer as it is now. The question goes when you disable the server in all open projects, or
remove it (since LSP4IJ 0.31.3).

The `check` can fail although the server is installed: with mise or asdf, the program of its command can be a shim,
which runs only where a version of its runtime is set. When the project sets none, the question says that the server
doesn't run in the project, by its name, and has another action first, as *Set Ruby 4.0.9 for This Project*. It sets the
version which the shim names, one which has the server, as the action of a [checkRuntime](#task-checkruntime) does, and
LSP4IJ then checks the server again. A version which the project sets already isn't replaced, and when mise or asdf
doesn't say whether it sets one, a notification says so, and nothing is set. The `versionManagers` of the `checkRuntime`
in the `start` of the installer name the runtime for mise and asdf; without one, the question stays as it is (since
LSP4IJ 0.31.3).

The server can also be in no version yet, while the program which installs it, the one of the first `exec` of the `run`,
as `gem`, is a shim, and the project sets no version. mise then runs the `gem` of the system, if there is one, and the
server would be installed for another Ruby than the one which you set later. The question, *Install Ruby LSP (language server)?*, says so,
and offers to set the newest version which is installed first (since LSP4IJ 0.31.3).

Once an action sets a version, LSP4IJ also checks the other servers of the project again whose `checkRuntime` names the
same tool: a server which is in that version loses its question, and a language server starts, also after *Not now*. A
server which is still missing after *Not now* doesn't ask again, and its *Cannot start server* notification from before
goes. A language server which runs already, and whose command starts a shim, is restarted if it is in that version.
Otherwise it keeps running with the runtime from before, and a notification says so. One which starts in a directory
with a version of its own keeps running too. A language server of another plugin, which starts it with its own code,
isn't restarted (since LSP4IJ 0.31.3).

A debug run doesn't wait for the answer: it ends as LSP4IJ asks, and its console says *Ruby Debug isn't installed, so
the debug session doesn't start.*, with the link *Install and debug again*, which installs the debug adapter as
*Install* does. Once *Install*, in the notification or the console, installed the debug adapter, LSP4IJ starts the
debug configuration again, unless you started it meanwhile. After *Not now*, the link starts the debug configuration
again, which asks again (since LSP4IJ 0.31.2).

LSP4IJ asks once per server: the files which open while the question waits don't ask again, and a restart of the
language server meanwhile asks it again, as when its notification went to the *Notifications* tool window without a
balloon. It doesn't ask for the
`check`, nor for the installations that you ask for: *Install if Needed* and *Reinstall* in the LSP console, and the
links of the `Installer` tab of a debug session. Without `scope`, or with `"scope": "lsp4ij"`, the installer installs without asking, as
before; LSP4IJ treats a `scope` which it doesn't know, or which isn't a string, as `"global"`.

A language server or debug adapter keeps the installer of the template it was created from: one created before LSP4IJ
0.30.3 has an installer without `scope`, which installs without asking. Add `"scope": "global"` to its `Installer` tab to
have LSP4IJ ask.

## Task showMessage

Shows a notification, as in the `onFail` of a check which finds that a tool is missing. The check of the Go language
server shows this one when `go` isn't installed:

```json
{
  "showMessage": {
    "name": "Go Language Server install problem",
    "content": [
      "<a href=\"https://go.dev/doc/install\">Install Go</a> to install the Go Language Server (<code>gopls</code>) using <code>go install</code>.",
      "Make sure <code>go</code> is in your PATH, then restart your IDE."
    ]
  }
}
```

* `name`: the title of the notification, `Error` by default.
* `content`: the message, in HTML: a string, or an array of strings, each a paragraph. Since LSP4IJ 0.31.1, each link is
  an action under the notification, after the `actions`, labelled with the text of the link, which stays in the
  message, and opens it in the browser; the example above has an action *Install Go*.
* `actions` (optional): an array of tasks, each an action of the notification, named by its `name`.

Without `actions`, the task shows the message as an error and fails, and the installation shows no notification of
its own. Since LSP4IJ 0.30.3, it also prints the message, as plain text with the URLs of its links, in the console of
the installation and in the IDE's log, as the balloons of the group of its notification can be turned off. A `run` of
the installer of a debug adapter which fails at it doesn't start the debug session, see
[When the installer runs](#when-the-installer-runs).

With `actions`, the task waits until the user clicks one of them, runs that task, and succeeds or fails as it does. A
notification closed without a click ends the task, which then fails.

## Task exec

Runs a command. The task succeeds when the command exits with 0 and writes nothing on its standard error, and, with
`outputMatches`, when its standard output matches it too.

| Key             | Value                                                                                                                                                                                                                                                                                                                                                                                                                                | Default                                                                                            |
|-----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|
| `command`       | the command: a string, which LSP4IJ splits at its spaces outside double quotes (since LSP4IJ 0.30.0: an earlier version splits it at each space), which has no escape for a `"`, keeps single quotes and leaves out an empty argument (see [Command](./UserDefinedLanguageServerTemplate.md#command)), or an array of its arguments, which has none of these limits; or an object of these by OS, as [`programArgs`](./UserDefinedLanguageServerTemplate.md#command). LSP4IJ expands the macros, such as `$USER_HOME$`, in each argument. It replaces the [properties](#properties) in each argument, then the macros, since LSP4IJ 0.30.3: an earlier version replaces only a whole `${server.command}`. | none: the task fails                                                                               |
| `workingDir`    | the directory in which the command runs, with properties and macros. LSP4IJ creates it if it doesn't exist.                                                                                                                                                                                                                                                                                                                          | the project's directory; in a [`start`](#before-each-start), the directory where the server starts |
| `timeout`       | the time in milliseconds after which LSP4IJ stops the command. The task then succeeds.                                                                                                                                                                                                                                                                                                                                               | none: LSP4IJ waits until the command ends; in a [`start`](#before-each-start), 30,000, and the task then fails |
| `ignoreStderr`  | `true` lets the task succeed when the command writes on its standard error, as `npm install` does with its warnings                                                                                                                                                                                                                                                                                                                  | `false`                                                                                            |
| `outputMatches` | a [regular expression](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/regex/Pattern.html) that the standard output of the command must match somewhere for the task to succeed, as a version, see [Output of the command](#output-of-the-command). Since LSP4IJ 0.30.2                                                                                                                                       | none: any output                                                                                   |

The console of the installation shows the command after `> `, the directory it runs in, the `PATH` in which LSP4IJ looks
it up, its output, and its exit code. The command gets the environment variables of the IDE and the
environment of its working directory, as a language server does (see
[Directory-specific environment variables](./UserDefinedLanguageServer.md#directory-specific-environment-variables)),
and LSP4IJ looks the command up in the `PATH` of that environment, so that `npm` is the one of the directory's `node`.

Two `exec` tasks with the same `workingDir` run one after the other, also in two IDEs, as those of the CSS and ESLint
installers, which install one npm package into `$USER_HOME$/.lsp4ij/lsp/vscode-langservers-extracted`. Since
LSP4IJ 0.31.2, a `node_modules` folder counts as the folder above it: an `npm install` in `node_modules` installs into
the folder above, as one in that folder does once it has a `package.json`.
An installation which started because its check failed, and waited, runs the check again once the other task is done.
If the check then passes, it skips the command and, since LSP4IJ 0.31.2, its later `exec` commands in that folder too,
as the `npm install` after an `npm init`. `Reinstall` and the links of the `Installer` tab skip none of them.

Example using `npm` to install [typescript-language-server](https://github.com/typescript-language-server/typescript-language-server),
as the bundled template does:

```json
{
  "id": "typescript-language-server",
  "name": "TypeScript Language Server",
  "minLsp4ijVersion": "0.31.1",
  "executeOnStartServer": false,
  "check": {
    "exec": {
      "name": "Trying current command",
      "command": "${server.command}",
      "timeout": 2000,
      "onSuccess": {
        "initialize": {
          "name": "Check that typescript-language-server starts"
        }
      }
    }
  },
  "run": {
    "exec": {
      "name": "Create the package.json of TypeScript Language Server",
      "workingDir": "${serverDist}",
      "ignoreStderr": true,
      "command": {
        "windows": "npm.cmd init -y --init-module=.none --workspaces=false",
        "default": "npm init -y --init-module=.none --workspaces=false"
      },
      "onSuccess": {
        "exec": {
          "name": "Install TypeScript Language Server",
          "workingDir": "${serverDist}",
          "ignoreStderr": true,
          "command": {
            "windows": "npm.cmd install typescript-language-server@latest typescript@6 --force --workspaces=false",
            "default": "npm install typescript-language-server@latest typescript@6 --force --workspaces=false"
          },
          "onSuccess": {
            "configureServer": {
              "name": "Configure TypeScript Language Server command",
              "command": {
                "windows": "\"${serverDist}/node_modules/.bin/typescript-language-server.cmd\" --stdio",
                "default": "\"${serverDist}/node_modules/.bin/typescript-language-server\" --stdio"
              }
            }
          }
        }
      }
    }
  }
}
```

npm installs into the first folder, from its working directory up, which has a `package.json` or a `node_modules`
folder. Run in a new, empty folder, `npm install` alone would install into a parent folder which has one, such as the
home directory. That's why `npm init -y` first creates a `package.json` in the folder of the server, `${serverDist}`,
`$USER_HOME$/.lsp4ij/lsp/typescript-language-server`. `npm install` then installs there, and the command is in
`${serverDist}/node_modules/.bin`. The two options cover setups which few users have:

* `--init-module=.none` ignores the user's own `~/.npm-init.js`, which `npm init` runs also with `-y`: a question of
  that script would wait forever, as nobody can answer it, and an error in it would fail the installation.
* `--workspaces=false`, for both commands, keeps the install in the folder of the server when a folder above it is an
  npm workspace which has that folder. npm 8 and later would install into the root of the workspace.

Name the version of each package, as `@latest`, or `@6` for a major version. Without one, the first install takes the
latest version and writes its range into the `package.json`, as `^4.0.0`, and `Reinstall` stays in that range: it never
installs version 5, and nothing says so. `@latest` always takes the latest version. `typescript@6` stays at TypeScript
6, as TypeScript 7 has no `tsserver`, which typescript-language-server runs.

Don't use `npm install --prefix .` instead: npm still reads `~/.npmrc` then, but ignores its global config file,
`etc/npmrc` in the folder of the global packages, which can have the registry or the proxy of a company. As the
installer doesn't declare `serverDist`, its `minLsp4ijVersion` makes an earlier LSP4IJ, which has no default
`${serverDist}`, refuse it, see [A minimum version of LSP4IJ](#a-minimum-version-of-lsp4ij).

An `exec` whose command still runs at its `timeout` succeeds: that's meant for a command which waits, as a language
server does, but a command which hangs, waits for input, or fails later, succeeds too. That's why the `check` above
runs the [initialize](#task-initialize) task once the `exec` of `${server.command}` succeeds. Use `exec` alone for a
command which ends by itself, as `node --version`.

### Output of the command

**Since LSP4IJ 0.30.2.** An earlier version ignores `outputMatches`: the `exec` succeeds whatever the command
prints, see [Compatibility with earlier versions of LSP4IJ](#compatibility-with-earlier-versions-of-lsp4ij).

With `outputMatches`, the task succeeds only if the standard output of the command matches the regular expression
somewhere, as Java's `Matcher.find()` does, besides the exit code and the standard error. Use `(?m)` for `^` and `$` to
match at the start and the end of each line. A check can so ask for a version of a tool, which an exit code doesn't
say. For instance, `dotnet --list-sdks` prints a line per .NET SDK, as `10.0.100 [/usr/local/share/dotnet/sdk]`, or
`10.0.100 [C:\Program Files\dotnet\sdk]` on Windows, and this check asks for the .NET SDK 10 or later: a line which
starts with a major version of two digits or more, so not `8.0.404` nor `9.0.300`, and a space after the version, so
not a preview, as `10.0.100-rc.2.25502.107`:

```json
{
  "exec": {
    "name": "Check the .NET SDK 10 or later",
    "command": "dotnet --list-sdks",
    "outputMatches": "(?m)^[1-9]\\d+\\.\\d+\\.\\d+\\s",
    "onFail": {
      "showMessage": {
        "name": ".NET SDK 10 or later not found",
        "content": "Install the <a href=\"https://dotnet.microsoft.com/download\">.NET SDK</a> 10 or later."
      }
    }
  }
}
```

The regular expression is in a JSON string, so each `\` of the regular expression is written `\\`. When the output
doesn't match, the console says so, with the output, and the task fails. A command which still runs at its `timeout`
succeeds only if what it printed until then matches. A regular expression which isn't valid fails the task, without
running the command, and the console says why.

## Task checkRuntime

Since LSP4IJ 0.30.3, the `checkRuntime` task checks that a runtime which the server needs runs, by running it, as
`node --version`:

```json
{
  "start": {
    "checkRuntime": {
      "name": "Check that Node.js runs where vscode-js-debug starts",
      "runtime": "Node.js",
      "url": "https://nodejs.org/",
      "program": ["node", "nodejs"],
      "command": "\"${runtime.program}\" --version",
      "versionManagers": {
        "mise": "node",
        "asdf": "nodejs"
      }
    }
  }
}
```

| Key               | Value                                                                                                                                                                              | Default                                                                          |
|-------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------|
| `runtime`         | the name of the runtime, in the message                                                                                                                                            | the program of the command                                                       |
| `url`             | the page which says how to install the runtime, which an action of the message, labelled with the name of the runtime, opens                                                       | none                                                                             |
| `program`         | the name of the program of the runtime, as `"java"`, or an array of its names, as `["node", "nodejs"]`. The command takes `${runtime.program}`: the program of the server's command when it is one of them, as `/opt/node/bin/node` or `/usr/bin/nodejs`, so that the check runs the one which the server runs, and otherwise the first of them which the PATH of the server finds, as for an npm script which starts with `#!/usr/bin/env node`, or the first name if it finds none | none |
| `command`         | the command which runs the runtime, as for an [exec](#task-exec): a string, an array, or either for each OS. `${server.command.program}` runs the program of the server's command. A command which is empty for the OS, or which has a property of LSP4IJ that the check doesn't have, as `${runtime.program}` without a `program`, or, since LSP4IJ 0.31.2, `${serverDist}` in an installer without an `id`, is an error of the installer, which the message says | none                                                                             |
| `workingDir`      | the directory where the command runs, with [properties](#properties) and macros. Since LSP4IJ 0.31.2, a property which the installer doesn't have is an error of the installer, which the message says | in a `start`, the directory where the server starts, and otherwise the project's |
| `timeout`         | the time in milliseconds after which LSP4IJ stops the command, and the task fails, as for a runtime which hangs                                                                   | 30,000                                                                           |
| `version`         | the versions of the runtime which the server supports, see [Supported versions](#supported-versions-of-the-runtime). Since LSP4IJ 0.31.3 | none |
| `versionManagers` | for each version manager, `mise` and `asdf`, the name of the tool of the runtime, as asdf names Node.js `nodejs` where mise names it `node`                                      | none                                                                             |

The task succeeds when the command ends with the exit code 0, whatever it writes on its standard error, as
`java -version` does. Before a start, the command runs in the environment of the server. It doesn't wait for an
installation which runs in its directory, since it installs nothing.

When the command fails, the task fails, and says why, unless it has an `onFail`, which then says it instead: the runtime
doesn't run, the command which failed, the directory where it ran, how it failed, as its exit code or its timeout, with
the last lines that it printed, and how to make the runtime run there. Before a start, the start shows it (see
[Before each start](#before-each-start)); in a `check` or a `run`, the task shows it in a notification, as a
[showMessage](#task-showmessage) without `actions` does: the installation shows no notification of its own, and a debug
adapter whose `run` fails at it doesn't start the debug session.

Since LSP4IJ 0.31.3, a `checkRuntime` whose `program` has `node` can use the Node.js which LSP4IJ
[downloads after asking](./UserGuide.md#download-of-nodejs), when the one of the `PATH` doesn't run or isn't in the
`version`. The message of a failed start offers the download, and the `run` of the installer finds the same Node.js and
its `npm`. This needs the `checkRuntime` as the first task of the `start`.

When the program of the command is a shim of a version manager that `versionManagers` names, and that version manager
has a version of the tool installed, the message has an action, as *Set Node.js 22.11.0 for This Project*, which sets the
newest of them for the project: it runs `mise use node@22.11.0`, which writes it in the `mise.toml` of the directory of
the project, or `asdf set nodejs 22.11.0` (`asdf local` before asdf 0.16), which writes it in its `.tool-versions`. A
version of asdf can be a name, as asdf-java's `temurin-21.0.1+12.0.LTS`. Before a start, it then starts the server again:
it runs the debug configuration again, or restarts the language server; in a `check` or a `run`, its notification asks
you to start it again. The action is offered only when the command ran in the project, where a version set for the
project applies.

The runtime can run although the server doesn't: when no version is set, the shim `ruby` of mise runs the Ruby of the
system, if there is one, but `rdbg` is only in the Ruby of mise. Before a start, a task without an `onFail` whose command
succeeded therefore also looks at the program of the server's command. If it is a shim of a version manager that
`versionManagers` names, and no version is set where the server starts, it runs the program with `--version`. When that
fails, the server doesn't start, and the message offers to set the version which the shim names (since LSP4IJ 0.31.3).

### Supported versions of the runtime

Since LSP4IJ 0.31.3, `version` says which versions of the runtime the server supports, as its documentation or its
package does:

| `version`    | The server supports                       |
|--------------|-------------------------------------------|
| `">=25"`     | 25.0.0 and every later version            |
| `">=22 <25"` | 22.0.0 and later, but not 25.0.0 or later |
| `"<25"`      | every version before 25.0.0               |

A version is numbers with dots between them, as `22` or `22.11.0`, and a missing number counts as 0. Nothing else is a
range, as `22`, `^22`, `>22`, `>= 22` or `v22`: the log of the IDE says so.

Only the [list of the runtimes](./UserGuide.md#runtimes) in the settings compares the version, which it reads in what
the `command` prints. The task itself doesn't: the server starts with any version of the runtime which runs. The list
has the runtimes which `start` checks itself, or in an `onSuccess`, but not those which only an `onFail` checks, as the
server doesn't need them otherwise.

## Task initialize

**Since LSP4IJ 0.30.2.** An earlier version ignores the task: in the `onSuccess` of an `exec`, it leaves the result of
the `exec` as it is, see
[Compatibility with earlier versions of LSP4IJ](#compatibility-with-earlier-versions-of-lsp4ij).

`initialize` checks that the language server or debug adapter starts and talks its protocol. It starts the server as
LSP4IJ starts it, with its command, working directory, environment variables and transport, sends it `initialize` (the
LSP request for a language server, the DAP request for a debug adapter), and succeeds only if the server answers within
the `timeout`. An answer which is an error succeeds too, since it shows that the server runs, and the console says so.
A server which can't be started, ends, or doesn't answer in time fails the check, so that the server gets installed.

Then the task ends the server: it sends `shutdown` and `exit` to a language server, or `disconnect` to a debug adapter,
and destroys the process if it hasn't ended within 2 seconds. It destroys the process at once when the installation is
cancelled.

```json
{
  "check": {
    "exec": {
      "name": "Trying current command",
      "command": "${server.command}",
      "timeout": 2000,
      "onSuccess": {
        "initialize": {
          "name": "Check that ruby-lsp starts",
          "timeout": 10000
        }
      }
    }
  }
}
```

* `timeout` (optional, `30000` by default): how long the task waits for the answer to `initialize`, from the start of
  the server, in milliseconds.

The bundled installers run `initialize` as the `onSuccess` of the `exec` of `${server.command}` which they ran before,
rather than as the `check` itself, so that an earlier version still checks with the `exec` alone: as the `check`,
`initialize` would leave it no check, and the server would count as installed. The cost is that LSP4IJ starts the
server twice to check it: for the `timeout` of the `exec`, then for `initialize`.

The `initialize` request of a language server has the initialization options of its settings, and the project's
folder as root, without client capabilities. A language server which runs already, which LSP4IJ attaches to, isn't
touched: the task succeeds. A debug adapter is reached as a debug session reaches it: over a socket to the port of
`${port}` in its command, or to the address which it prints as its debug server ready pattern says, and otherwise over
its standard input and output.

## Task fileExists

**Since LSP4IJ 0.30.0**, with the globs of `file`. An earlier version ignores the task: as the whole `check`, it leaves
the installer no check, and the server counts as installed, see
[Compatibility with earlier versions of LSP4IJ](#compatibility-with-earlier-versions-of-lsp4ij).

Checks that a file exists, as the server that the `run` of the installer installs, so that the installation doesn't run
again once the server is there. Example: the check of clangd, whose archive has a folder named after the version of
clangd, as `clangd_19.1.2/`:

```json
{
  "check": {
    "fileExists": {
      "name": "Check if clangd is installed",
      "file": {
        "windows": "${serverDist}/clangd*/bin/clangd.exe",
        "default": "${serverDist}/clangd*/bin/clangd"
      },
      "onSuccess": {
        "replaceTemplateCommand": {
          "name": "Configure Clangd server command",
          "templateCommand": "clangd",
          "command": "\"${check.file}\""
        }
      }
    }
  }
}
```

* `file`: the path of the file, by OS and architecture as the `url` of a [download](#task-download), with the properties
  of the installer, as `${serverDist}`, and macros, as `$USER_HOME$`. Its segments can have the globs `*` and `?`, as
  `clangd*`, and `**` for any number of folders.
* The file found is `${check.file}`, since LSP4IJ 0.30.2, for the tasks that run after the check, as its `onSuccess`:
  the path as written in `file`, with the properties resolved, the macros kept and the globs replaced by the names
  found, as `$USER_HOME$/.lsp4ij/lsp/clangd/clangd_19.1.2/bin/clangd`, in the form of the `${output.dir}` of a download.
  Of several files that the globs match, it is the last in natural order, which compares the numbers in a name by their
  value, from the first segment on: `clangd_19.1.10/bin/clangd` after `clangd_19.1.2/bin/clangd`. A `fileExists` which
  finds no file, or whose `file` has a property which the installer doesn't have, removes `${check.file}`.

When the check finds the server installed, the `run` doesn't run, so a server created from the template would keep the
command of the template: a [replaceTemplateCommand](#task-replacetemplatecommand) in the `onSuccess` of the check gives
it the command that the download gives, from `${check.file}`.

## Task download

Structure of a `download` task:

```json5
{
  "download": {
    "id": "...",
    "name": "...",
    "url": "...",
    "sha256": "...",
    "output": {
      "dir": "...",
      "file": {
        "name": "...",
        "executable": true
      }
    },
    "onFail": {},
    "onSuccess": {}
  }
}
```

| Key      | Value                                                                                          | Default                                     |
|----------|------------------------------------------------------------------------------------------------|---------------------------------------------|
| `url`    | the URL of the file, one for all, or by OS and architecture, see [below](#unique-url)          | none                                        |
| `sha256` | the checksum of the file of `url`, by OS and architecture, see [Checksum](#checksum)           | none: the file isn't checked                |
| `github` | the latest release of a GitHub repository, see [GitHub asset download](#github-asset-download) | none                                        |
| `maven`  | the latest version on Maven Central, see [Maven artifact download](#maven-artifact-download)   | none                                        |
| `nodejs` | the newest release of Node.js, see [Node.js download](#nodejs-download)                        | none                                        |
| `output` | where the server goes, see [Output customization](#output-customization)                       | a new folder `$USER_HOME$/.lsp4ij/<random>` |

LSP4IJ takes the URL from `github` when it has an `owner`, a `repository` and an `asset`, or else from `maven` when it
has a `groupId` and an `artifactId`, or else from `nodejs`. When they give no URL, as when GitHub can't be reached, LSP4IJ falls back to `url`,
and the console says so. The notification of the installation is then a warning, which names the URL that was installed
and says why the latest release wasn't found, as the rate limit of the GitHub API: the fixed version of `url` may be
older than the latest release, which a reinstall later installs. Without a URL for the OS and the architecture, the
task fails.

LSP4IJ downloads the file into a temporary folder. An archive, such as a `.zip`, `.vsix`, `.tar`, `.tar.gz` or `.tgz`
file, is extracted into `output.dir`, and a `.gz` file that isn't a `.tar.gz` is decompressed there, as the one that
the rust-analyzer installer downloads on Linux and macOS. Any other file is copied there, under `output.file.name` or
its own name, in place of the file of an earlier installation. The name of the downloaded file, by which LSP4IJ also
recognizes an archive, is the last segment of the path of the URL, without its query or fragment.

Example: downloading a JAR and configuring the start command

```json
{
  "id": "camel-lsp-server",
  "name": "Camel Language Server",
  "minLsp4ijVersion": "0.31.1",
  "check": {},
  "run": {
    "download": {
      "name": "Download Camel Language Server",
      "url": "https://repo1.maven.org/maven2/com/github/camel-tooling/camel-lsp-server/1.31.0/camel-lsp-server-1.31.0.jar",
      "output": {
        "dir": "${serverDist}"
      },
      "onSuccess": {
        "configureServer": {
          "name": "Configure Camel Language Server command",
          "command": "java -jar \"${output.dir}/${output.file.name}\""
        }
      }
    }
  }
}
```

> `configureServer.command` supports variable substitution with `${output.dir}` and `${output.file.name}`.
> These values are resolved from the `output` object of the preceding `download` task.

In this example, `check` is empty, so the server counts as installed at the first start, and only `Reinstall`,
`Run Installation` and `Check / Run Installation` download it (see [When the installer runs](#when-the-installer-runs)).
The bundled [camel-lsp-server installer](../src/main/resources/templates/lsp/camel-lsp-server/installer.json) checks
first that the JAR is in its folder, and downloads the latest version from Maven Central, with this `url` as a
fallback.

### Unique URL:

```json
{
  "download": {
    "url": "<same URL for all OS>"
  }
}
```

### OS-specific URLs:

```json
{
  "download": {
    "url": {
      "windows": "<windows URL>",
      "default": "<linux/mac URL>"
    }
  }
}
```

you can find a sample with [clangd installer](../src/main/resources/templates/lsp/clangd/installer.json)

### OS and architecture-specific URLs:

```json
{
  "download": {
    "url": {
      "windows": {
        "x86_64": "<URL for win x86_64>",
        "x86": "<URL for win x86>"
      },
      "default": "<URL for linux/mac>"
    }
  }
}
```

A value by OS has the keys `windows`, `mac`, `unix` (Linux and other Unix systems) and `default`: LSP4IJ takes the key
of the OS it runs on, or else `default`. A value by architecture, inside one of them, has the keys of the CPU: LSP4IJ
takes IntelliJ's name for it, `x86_64`, `x86`, `arm64` or `arm32`, or else the `os.arch` of the JVM, such as `amd64` or
`aarch64`, or else `default`. So `x86_64` and `arm64` match on every OS. The `asset` of `github`, and the `dir` and the
`file.name` of `output`, take the same keys.

### GitHub asset download:

If DAP/LSP server can be downloaded from GitHub release like https://github.com/clojure-lsp/clojure-lsp/releases
you can use the `github` JSON object to download the proper asset: 

```json
{
  "download": {
    "github": {
      "owner": "clojure-lsp",
      "repository": "clojure-lsp",
      "prerelease": false,
      "asset": {
        "windows": "clojure-lsp-native-windows-amd64.zip",
        "unix": {
          "amd64": "clojure-lsp-native-linux-amd64.zip",
          "arm64": "clojure-lsp-native-linux-aarch64.zip"
        },
        "mac": {
          "aarch64": "clojure-lsp-native-macos-aarch64.zip",
          "x86_64": "clojure-lsp-native-macos-amd64.zip"
        }
      }
    }
  }
}
```

When the download occurs, LSP4IJ requests the 100 newest releases of the repository,
`https://api.github.com/repos/${owner}/${repository}/releases?per_page=100`: in the previous sample,
https://api.github.com/repos/clojure-lsp/clojure-lsp/releases?per_page=100. It takes the newest of them whose
`prerelease` is the `prerelease` of the task, and in it the first asset whose name matches `asset`, and downloads its
`browser_download_url`. When that release has no such asset, LSP4IJ doesn't look at older releases, and falls back to
`url`. It requests the releases of a repository once per IDE session. The rate limit of the GitHub API can stop it: a
[GitHub token](#github-token) raises it.

When the GitHub API gives no releases, as at its [rate limit](#github-api-rate-limit), or behind a proxy which lets only
`github.com` through, a download of a release which isn't a prerelease, whose `asset` has no `*`, gets the asset of that
name from the latest release without the API, at
`https://github.com/${owner}/${repository}/releases/latest/download/${asset}`: in the previous sample on Linux,
https://github.com/clojure-lsp/clojure-lsp/releases/latest/download/clojure-lsp-native-linux-amd64.zip. GitHub's latest
release is the newest which is neither a draft nor a prerelease. This works for an asset whose name has no version, and
`asset` must then be its whole name, in the same case as on GitHub. When the latest release has no asset of that name, LSP4IJ
falls back to `url`.

 * `owner` (required) the github owner.
 * `repository` (required) the github repository. 
 * `prerelease` (optional): `true` takes the newest prerelease, and `false`, the default, the newest release which isn't
   a prerelease.
 * `asset` (required) is used to select the proper file to download. Without `*`, the name of the asset must contain
   `asset`, ignoring case. With `*`, which stands for any text, the whole name must match, as for an asset whose name
   has a version or a timestamp. Every other character stands for itself, also one which means something in a regular
   expression, such as `[`, `(`, `+` or `?`.

```json
{
  "asset": "perllsp-*-x86_64-unknown-linux-gnu.tar.gz"
}
```

If there is an asset per OS and with architecture, you can write:

```json
{
  "asset": {
    "windows": "clojure-lsp-native-windows-amd64.zip",
    "unix": {
      "amd64": "clojure-lsp-native-linux-amd64.zip",
      "arm64": "clojure-lsp-native-linux-aarch64.zip"
    },
    "mac": {
      "aarch64": "clojure-lsp-native-macos-aarch64.zip",
      "x86_64": "clojure-lsp-native-macos-amd64.zip"
    }
  }
}
```

Samples:

* [clangd installer](../src/main/resources/templates/lsp/clangd/installer.json)
* [clojure-lsp installer](../src/main/resources/templates/lsp/clojure-lsp/installer.json)
* [rust-analyzer installer](../src/main/resources/templates/lsp/rust-analyzer/installer.json)

#### GitHub token

**Since LSP4IJ 0.30.2.** An earlier version sends no token, see
[Compatibility with earlier versions of LSP4IJ](#compatibility-with-earlier-versions-of-lsp4ij).

A `github` download asks the GitHub API, `api.github.com`, for the releases of the repository. Without a token, the
GitHub API allows 60 requests an hour per IP address, which all the IDEs and tools behind one address share, as on a
corporate network, a VPN or CI runners. When they are used up, LSP4IJ falls back to `url`, and a download without `url`
fails until the limit resets. With a GitHub token, the limit is 5,000 requests an hour.

Any token works, as a fine-grained personal access token, or the one that `gh auth token` prints: public repositories
need no scope or permission. The 5,000 requests an hour are per GitHub user: all the tokens of a user share them. In
GitHub Actions, the `GITHUB_TOKEN` of a workflow allows 1,000 requests an hour per repository.

A token doesn't make private repositories work: a `github` download supports public repositories only. With a token
that can read a private repository, the GitHub API lists its releases, but the token goes with the request to the GitHub
API only, so the assets of a private repository don't download.

##### Where LSP4IJ finds the token

LSP4IJ takes the first of these that has a token, at each request to the GitHub API:

1. **The environment variable `GITHUB_TOKEN`, or else `GH_TOKEN`**, the variable that the `gh` CLI reads. As with the
   `gh` CLI, the environment comes before the stored settings. The variable must be in the environment of the IDE, as
   for the commands of `exec` tasks: set in the shell that starts the IDE, or, for an IDE started from the Dock on macOS,
   in the profile of the login shell, as `~/.zprofile` or `~/.zshrc`, which the IDE reads when it starts. After setting
   it, restart the IDE.
2. **The GitHub token of the LSP4IJ settings**, in *Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers*, tab *Configuration*. It
   is kept in the IDE's Password Safe, for all the projects, never in a settings file, and the field doesn't show it.
   Emptying the field removes it.

Without any of them, the request has no token, as before.

![The GitHub token of the LSP4IJ settings](./images/user-defined-ls/GitHubTokenSetting.png)

On Windows and Linux, an IDE started from the Start menu or a desktop launcher doesn't see a token that a shell profile,
as `~/.bashrc`, exports. The setting needs no environment variable: it is the way to give a token to such an IDE.

LSP4IJ doesn't send the token with the download of the asset, nor to another host, even on a redirect. The console, the
notifications and the log never show it: they name where it comes from, as `the token of the environment variable
GITHUB_TOKEN` or `the token of the LSP4IJ settings`.

##### GitHub API rate limit

When a request to the GitHub API fails, the console says why:

| The console says                                     | Because                                                                                                                                                                                                      |
|------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `GitHub API rate limit reached`                      | the 60 requests an hour, or those of the token, are used up; the console says when the limit resets, and, without a token, where to set one                                                                  |
| `GitHub API refused the token ... (HTTP 401)`        | the token is invalid or has expired; the console says where it comes from, and how to replace it                                                                                                             |
| `... enforces SAML single sign-on`                   | the owner of the repository is an organization which enforces SAML single sign-on, and the token isn't authorized for it; the console shows the link which authorizes it, for an hour, when GitHub gives one |
| `the token lacks the permission ...`                 | the token, as a fine-grained one, hasn't the permissions that GitHub names                                                                                                                                   |
| `the repository ... was not found, or it is private` | the `owner` or the `repository` of the download is wrong, or the repository is private                                                                                                                       |

When GitHub refuses the token, as for these messages, or the rate limit of the token is reached, LSP4IJ tries the
request once again without the token, since the releases of a public repository don't need one, and the console says
so. This is the same for a token of the environment or of the settings.

When a download without `url` fails for one of these reasons, the notification of the failed installation says why
too, as the console does, and so does the notification of a download of the latest release without the API (see
[GitHub asset download](#github-asset-download)). At the rate limit, for example:

> Installation of rust-analyzer (language server) failed.
>
> GitHub API rate limit reached: 60 requests an hour (HTTP 403). It resets at 15:35:07 (local time). A GitHub token in
> Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers, tab Configuration, or in the environment variable GITHUB_TOKEN of the
> IDE, raises the limit to 5,000 requests an hour.

![The notification of an installation which the rate limit of the GitHub API stopped](./images/user-defined-ls/GitHubRateLimitNotification.png)

The IDE's log, `idea.log` (*Help | Show Log in Finder*, *Explorer* or *Files*), has a line for each download, with its
URL, where the URL comes from and how long it took, and a warning for a rate limit, a refused token or a failed
download. With `#com.redhat.devtools.lsp4ij.installation` in *Help | Diagnostic Tools | Debug Log Settings*, it also
has each request to the GitHub API, with its status, its rate limit and how long it took. The log never has the token.

### Maven artifact download

If the DAP/LSP server is published on [Maven Central](https://central.sonatype.com), you can use the `maven` object in your installer JSON to download the corresponding artifact:

```json
{
  "download": {
    "name": "Download Camel Language Server",
    "maven": {
      "groupId": "com.github.camel-tooling",
      "artifactId": "camel-lsp-server"
    }
  }
}
```

When the download occurs:

1. The `maven-metadata.xml` of the artifact on Maven Central, which Maven itself reads, is requested:
   ```
   https://repo1.maven.org/maven2/com/github/camel-tooling/camel-lsp-server/maven-metadata.xml
   ```
2. Its `release` is the version to download, or else the last of its versions which isn't a `-SNAPSHOT`. The search of
   Maven Central isn't used: its index of an artifact can miss months of releases.
3. The download URL is then computed as:
   ```
   https://repo1.maven.org/maven2/{groupId with slashes}/{artifactId}/{version}/{artifactId}-{version}.jar
   ```

For example, if the groupId is `com.github.camel-tooling` and the artifactId is `camel-lsp-server`, the computed download URL might be:
```
https://repo1.maven.org/maven2/com/github/camel-tooling/camel-lsp-server/1.5.0/camel-lsp-server-1.5.0.jar
```

LSP4IJ requests the version once per IDE session. When Maven Central gives none, as when it can't be reached or its
metadata has no release, the task falls back to `url`.

**Fields:**

- `groupId` (required): Maven group ID.
- `artifactId` (required): Maven artifact ID.

**Sample:**

- [Camel Language Server installer](../src/main/resources/templates/lsp/camel-lsp-server/installer.json)

### Node.js download

**Since LSP4IJ 0.31.3.** An earlier version ignores `nodejs`.

`nodejs` downloads the newest release of Node.js for the OS and the architecture from [nodejs.org](https://nodejs.org),
x64 or arm64, as the archive which needs no installation:

```json
{
  "download": {
    "name": "Download Node.js",
    "nodejs": {
      "version": ">=22"
    },
    "output": {
      "dir": "$USER_HOME$/.lsp4ij/my-server/nodejs",
      "stripRootFolder": true
    }
  }
}
```

**Fields:**

- `version` (optional): the versions to take the newest of, in the form of the
  [`version` of a `checkRuntime`](#supported-versions-of-the-runtime). Without it, any version.
- `release-type` (optional): `lts`, the default, for the newest release with long-term support, or `current` for the
  newest release.

LSP4IJ reads the releases in https://nodejs.org/dist/index.json, and the checksum of the archive in the
`SHASUMS256.txt` of the release. An archive without a checksum isn't downloaded, and one with another checksum isn't
installed, see [Checksum](#checksum). When nodejs.org gives no release, the task falls back to `url`.

### Checksum

**Since LSP4IJ 0.31.3.** An earlier version ignores `sha256`, and installs the file unchecked.

`sha256` is the SHA-256 checksum of the file of `url`, in hexadecimal:

```json
{
  "download": {
    "name": "Download my server",
    "url": {
      "windows": "https://example.com/my-server-1.0-windows.zip",
      "default": "https://example.com/my-server-1.0.tar.gz"
    },
    "sha256": {
      "windows": "41319cc1ed09ff2ec785fcc23343867d03e9479c5ebed3546a7fa50fb220729a",
      "default": "61736b6519adcc3142aba5a7cffe0763cd750f96b58a27ea4c95f109d9fe6515"
    }
  }
}
```

LSP4IJ checks the file after the download, and before it extracts or replaces anything. With another checksum, or when
`sha256` has none for the OS and the architecture, the task fails, and the server which is installed stays as it is.
`sha256` is for the file of `url` only: a file which `github` or `maven` finds isn't checked, and `nodejs` brings its
own checksum.

#### Output customization

You can customize the output directory and executable name, as the
[rust-analyzer installer](../src/main/resources/templates/lsp/rust-analyzer/installer.json) does, whose `${serverDist}`
is the folder of its `id`, `$USER_HOME$/.lsp4ij/lsp/rust-analyzer`:

```json5
{
  "output": {
    "dir": "${serverDist}",
    "file": {
      "name": {
        "windows": "rust-analyzer.exe",
        "unix": {
          "x86_64": "rust-analyzer-x86_64-unknown-linux-gnu",
          "arm64": "rust-analyzer-aarch64-unknown-linux-gnu"
        },
        "mac": {
          "x86_64": "rust-analyzer-x86_64-apple-darwin",
          "arm64": "rust-analyzer-aarch64-apple-darwin"
        }
      },
      "executable": true
    }
  }
}
```

* `dir`: base folder where the downloaded file will be saved or extracted, by OS and architecture, with
  [properties](#properties) and macros. LSP4IJ creates it if it doesn't exist. Without it, LSP4IJ creates a new folder
  in `$USER_HOME$/.lsp4ij` at each download.
  The value is available as `${output.dir}` for use in other tasks, with the properties replaced and the macros kept,
  as `$USER_HOME$/.lsp4ij/lsp/rust-analyzer`.
  An archive with a single root folder, as `perllsp-0.17.0-x86_64-unknown-linux-gnu/`, is extracted with that folder,
  which is then added to `${output.dir}`.
* `stripRootFolder` (optional, `false` by default): extracts the content of the single root folder of the archive into
  `dir` itself, so the server is found at the same place from one version to the next, as the
  [perl-lsp installer](../src/main/resources/templates/lsp/perl-lsp/installer.json) does. Since LSP4IJ 0.30.2: an
  earlier version ignores it, and extracts the archive with its root folder, so the server isn't where a check or a
  command that looks in `dir` itself expects it.
* `file.name`: name of the executable file (registered as `${output.file.name}`), by OS and architecture. When it is
  set, the task fails if the file isn't in `${output.dir}` after the download. A file which isn't an archive is saved
  under this name, and without it, under its own name, the last segment of the path of the URL without its query or
  fragment, which is then `${output.file.name}`.
* `file.executable` (optional, `false` by default): `true` makes the file of `file.name` executable.

## Task configureServer

Used to set the server launch command:

```json5
{
  "configureServer": {
    "name": "Configure Camel Language Server command",
    "command": "java -jar \"${output.dir}/${output.file.name}\""
  }
}
```

* `command`: the command, by OS and architecture, with the properties of the installer and of the tasks before it, as
  `${output.dir}` and `${output.file.name}` of a [download](#task-download), or `${check.file}` of a
  [fileExists](#task-fileexists). A command with `${check.file}` that no `fileExists` found a file for, or with
  `${serverDist}` or a `${server.…}`, `${runtime.…}` or `${output.…}` which the installer doesn't have (see
  [Properties](#properties)), as `${output.dir}` without a download, is an error, and the command of the server stays as it is.

## Task replaceTemplateCommand

**Since LSP4IJ 0.30.2.** An earlier version ignores the task: the server keeps the command of its template, and the
check still passes, see [Compatibility with earlier versions of LSP4IJ](#compatibility-with-earlier-versions-of-lsp4ij).

Sets the server launch command, as [configureServer](#task-configureserver) does, but only while the server has the
command of its template. In the `onSuccess` of a check, which also runs with *Install if Needed*, it
gives a server created from the template the command of the file that the check found, and leaves a command that the
user or a download gave the server as it is:

```json5
{
  "replaceTemplateCommand": {
    "name": "Configure Clangd server command",
    "templateCommand": "clangd",
    "command": "\"${check.file}\""
  }
}
```

* `templateCommand`: the command of the template, by OS and architecture, as its `programArgs`, or the `launch` of a
  debug adapter, compared as written. While the server has another command, the task leaves it as it is and succeeds.
  On an OS without a `templateCommand`, the task never changes the command.
* `command`: the command that replaces it, as the `command` of a `configureServer`.

## Task setInput

**Since LSP4IJ 0.30.3.** An earlier version ignores the task, and doesn't know the inputs of a template either, see
[Compatibility with earlier versions of LSP4IJ](#compatibility-with-earlier-versions-of-lsp4ij).

Sets [inputs](./UserDefinedLanguageServerTemplate.md#inputs) of the command of a language server, which the command
takes as `${input:id}`, instead of the whole command, as [configureServer](#task-configureserver) does. So the changes
that the user made to the command, such as an extra argument, stay after **Reinstall**:

```json5
{
  "setInput": {
    "name": "Set the path of the camel-lsp-server JAR",
    "installpath": "${output.dir}/${output.file.name}"
  }
}
```

for a template whose command takes the input, which the installer fills in:

```json
{
  "programArgs": {
    "default": "java -jar \"${input:installpath}\""
  },
  "inputs": [
    { "id": "installpath", "description": "Path to the camel-lsp-server JAR", "filledBy": "installer" }
  ]
}
```

* Each key of the task other than `name`, `id`, `onFail` and `onSuccess` is the id of an input, and its value the
  value of the input, by OS and architecture as the `command` of a `configureServer`, with the properties of the
  installer and of the tasks before it, as `${output.dir}` and `${output.file.name}` of a [download](#task-download).
  An input whose id is one of those four keys can't be set by the task. An input without a value for the OS is left as
  it is.
* The task fails when the server has no input of one of its ids, as one whose template doesn't declare it, or a debug
  adapter, which has no inputs. It still sets the other inputs.
* The settings of the language server show the value, which the user can still change. An input which only the
  installer sets is `"filledBy": "installer"` in the template, so that the settings don't ask the user for it.

## Task textMateBundle

**Since LSP4IJ 0.31.3.** An earlier version ignores the task.

A file of a language which the IDE doesn't know has no syntax colors without a TextMate bundle, unless its language
server has semantic tokens. This task installs the grammars of a VS Code extension:

```json5
{
  "start": {
    "checkRuntime": {
      // ...
      "onSuccess": {
        "textMateBundle": {
          "name": "Install Expert TextMate grammars",
          "bundle": "elixir",
          "files": ["*.ex", "*.exs"],
          "url": "https://open-vsx.org/api/ExpertLSP/expert/0.8.0/file/ExpertLSP.expert-0.8.0.vsix",
          "sha256": "7e4d46677851a52ae5cbe632082a526826c3e9a6017095fc6ddfef872022cd31"
        }
      }
    }
  }
}
```

* `bundle` is the name of their folder, `~/.lsp4ij/textmate/<bundle>`.
* `url` is the archive of the extension. Its path ends with `.vsix` or `.zip`, and its `package.json` has the `grammars`. LSP4IJ runs
  nothing of the extension, and doesn't unpack its `node_modules`. It leaves out the `configuration` of a language, as
  its comments and brackets, and the `snippets` which IntelliJ can't read.
* `sha256` is the checksum of the archive. With another `sha256`, as of a newer version, LSP4IJ installs that one. It
  keeps the previous one, which another IDE with another version of LSP4IJ can use.
* `files` are the files which the grammars color. LSP4IJ installs nothing if the IDE has colors for one of them, as of a
  plugin or of a TextMate bundle of the user, unless it replaces an earlier version of its own. A bundle which the user adds later in
  `Settings | Editor | TextMate Bundles` replaces the one of LSP4IJ.

The task runs in the background and always succeeds, as the server works without colors. If it fails, a notification
says why, and the next start of the IDE tries again. Use it in the `start`, after the `checkRuntime`, so that it also
runs for a server which was installed otherwise. It does nothing when the TextMate plugin of the IDE is disabled.

The colors stay when the server is removed. To remove them too, delete the folder after the server, and restart the IDE:
while the server is there, its next start installs them again.

## Compatibility with earlier versions of LSP4IJ

LSP4IJ runs installers since 0.14.0, which has almost all the tasks and keys of this page. An earlier version ignores
`installer.json`. These came later, and their sections say since which version:

| Since  | Task or key                                                                                                                                  | What an earlier version does                                                                                                                                                     |
|--------|----------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 0.30.0 | the [`fileExists`](#task-fileexists) task, with the globs `*`, `?` and `**` of its `file`                                                    | ignores it: as the whole `check`, it leaves the installer no check, so the server counts as installed and is never installed by itself                                           |
| 0.30.0 | the `command` of an [`exec`](#task-exec) as a string with an argument in double quotes                                                       | splits the string at each space, also inside the double quotes, which stay in the arguments: give such a command as an array of its arguments                                    |
| 0.30.2 | [`outputMatches`](#output-of-the-command) of an `exec`                                                                                       | ignores it: the `exec` succeeds whatever the command prints                                                                                                                      |
| 0.30.2 | the [`initialize`](#task-initialize) task                                                                                                    | ignores it: in the `onSuccess` of an `exec`, it leaves the result of the `exec` as it is                                                                                         |
| 0.30.2 | the [`replaceTemplateCommand`](#task-replacetemplatecommand) task, with its `templateCommand`                                                | ignores it: the server keeps the command of its template, and the check still passes                                                                                             |
| 0.30.2 | `${check.file}`, the file that a [`fileExists`](#task-fileexists) found                                                                      | doesn't replace it: a `configureServer` would give the server a command with `${check.file}` in it                                                                               |
| 0.30.2 | [`stripRootFolder`](#output-customization) of the `output` of a `download`                                                                   | ignores it: it extracts the archive with its root folder, which it adds to `${output.dir}`, so the server isn't where a check or a command that looks in `dir` itself expects it |
| 0.30.2 | the [GitHub token](#github-token): `GITHUB_TOKEN` or `GH_TOKEN`, and the token of the LSP4IJ settings                                        | sends no token: the GitHub API allows 60 requests an hour per IP address                                                                                                         |
| 0.30.3 | [`minLsp4ijVersion`](#a-minimum-version-of-lsp4ij) of `installer.json` and `template.json`                                                   | ignores it: it reads the file as any other                                                                                                                                       |
| 0.30.3 | the [`setInput`](#task-setinput) task, and the [`inputs`](./UserDefinedLanguageServerTemplate.md#inputs) of `template.json`                  | ignores both: the command keeps `${input:id}`, which the server gets as it is, so a template with inputs needs `"minLsp4ijVersion": "0.30.3"`                                    |
| 0.30.3 | [`"scope": "global"`](#installers-which-install-outside-lsp4ij) of `installer.json`                                                          | ignores it: it installs the server by itself without asking                                                                                                                      |
| 0.30.3 | the [`start`](#before-each-start) of `installer.json`, with `${server.workingDir}` and `${server.command.program}`                          | ignores the `start`: the server starts without the check |
| 0.30.3 | the [`checkRuntime`](#task-checkruntime) task                                                                                                | ignores it: in an `onFail`, the task which has it fails without its message; as the whole `check` or `run`, it leaves the installer none |
| 0.30.3 | the [properties](#properties) in the arguments of the `command` of an `exec`                                                                 | passes `${name}` to the command as it is: give the value itself |
| 0.31.0 | `${file}` in the `launch` command of a debug adapter's `template.json`, see [LSP4IJ placeholders](./dap/UserGuide.md#lsp4ij-placeholders)   | starts the debug adapter with `${file}` as it is, so a template whose command takes it needs `"minLsp4ijVersion": "0.31.0"`, as Ruby Debug's |
| 0.31.1 | the default [`${serverDist}`](#properties), the folder of the `id` of an installer which doesn't declare `serverDist` | doesn't replace `${serverDist}`: a `fileExists` doesn't find the server, a `download` or the `workingDir` of an `exec` creates a folder named `${serverDist}` in the directory of the IDE, or fails, as in `/` for an IDE started from the Dock, and a `configureServer` gives the server a command with `${serverDist}` in it. So an installer which uses it without declaring it needs `"minLsp4ijVersion": "0.31.1"`, as the bundled installers have: 0.30.3 and later refuse it, and say why, but 0.30.2 and earlier don't know `minLsp4ijVersion`, and can't install its server |
| 0.31.3 | [`sha256`](#checksum) of a `download` | ignores it: it installs the file unchecked |
| 0.31.3 | [`nodejs`](#nodejs-download) of a `download` | ignores it: it downloads the `url`, and fails without one |
| 0.31.3 | the [`version`](#supported-versions-of-the-runtime) of a `checkRuntime` | ignores it: it has no list of the runtimes |
| 0.31.3 | the [`textMateBundle`](#task-textmatebundle) task | ignores it: the files have no colors |

### What an earlier version does with what it doesn't know

Every version from 0.14.0 to 0.30.1 treats a task or a key that it doesn't know in the same way:

* A task of a type that it doesn't know is no task:
  * in an `onSuccess` or an `onFail`, the task which has it succeeds or fails as it would without it;
  * as the whole `check`, it leaves the installer no check, so the server counts as installed, and LSP4IJ never
    installs it by itself;
  * as the whole `run`, it leaves the installer nothing to install.
* A key that it doesn't know is ignored, as is any key that LSP4IJ doesn't read.

### When it matters

An earlier version of LSP4IJ reads:

* a template that you [export](./UserDefinedLanguageServer.md#exporting-templates) and share with someone whose LSP4IJ
  is earlier;
* the `installer.json` of a plugin which bundles one and supports several versions of LSP4IJ;
* the installer that a language server keeps in the settings of the IDE, from the template it was created from, when
  the IDE goes back to an earlier LSP4IJ.

A template bundled with LSP4IJ ships with the LSP4IJ which reads it, but a language server created from it is in the
last case.

So put a task that an earlier version doesn't know in the `onSuccess` of one that it knows, as the bundled installers
put `initialize` after the `exec` of `${server.command}`, and `replaceTemplateCommand` after a `fileExists`: an earlier
version then decides with the task that it knows alone, while as the whole `check`, the newer task would leave it no
check.

### A minimum version of LSP4IJ

Since 0.30.3, an `installer.json` or a [`template.json`](./UserDefinedLanguageServerTemplate.md#fields) can say the
earliest version of LSP4IJ which reads it, with `minLsp4ijVersion`:

```json
{
  "name": "My server",
  "minLsp4ijVersion": "0.31.0",
  "check": {},
  "run": {}
}
```

An earlier LSP4IJ, from 0.30.3 on, then refuses the file, with a message such as `The installer "My server" needs
LSP4IJ 0.31.0 or later, and this is 0.30.3.`:

* it neither checks nor runs the installer, also the copy that a language server or a debug adapter keeps in the
  settings of the IDE. At the start of the server, the installer counts as one that it can't check: the server starts
  as one without an installer, rather than as installed or not, and a notification says why;
* it doesn't import the template, nor create a language server or a debug adapter from it, also when only its
  `installer.json` says a minimum.

Without `minLsp4ijVersion`, there is no minimum: every version reads the file as before. A file needs it only once it
uses a task or a key that an earlier version would misread, as those of the table above. A build of LSP4IJ before its
release, as `0.31.0-SNAPSHOT`, counts as that version.

LSP4IJ 0.30.2 and earlier don't know `minLsp4ijVersion`, and ignore it as any key that they don't know. So a new task
or key still has to work, or do nothing, in those versions, as in [When it matters](#when-it-matters), where it can. The
default `${serverDist}` can't: an installer which names no folder of LSP4IJ, as the bundled installers since 0.31.1,
can't install its server in those versions, as the [table above](#compatibility-with-earlier-versions-of-lsp4ij) says.
