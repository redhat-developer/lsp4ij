# User guide

## Getting started

LSP4IJ gives the editors of your files the features of a language server, such as completion, diagnostics and hover.
A language server comes from a plugin which [integrates it](./DeveloperGuide.md), or from a definition that you add:

1. Open the [New Language Server dialog](./UserDefinedLanguageServer.md#new-language-server-dialog), with the `+` of
   `Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers` or the menu of the
   [LSP console](#lsp-console).
2. Click `Choose template...` to start from one of the [templates](./UserDefinedLanguageServer.md#default-template),
   most of which install their language server, or set the command of the language server in the
   [Server tab](./UserDefinedLanguageServer.md#server-tab) and the files that it serves in the
   [Mappings tab](./UserDefinedLanguageServer.md#mappings-tab).
3. Click `OK`, and open a file that the language server serves: LSP4IJ starts it.

When no language server is configured, the LSP console says `No language servers`, with a `Getting Started` link to
this page, and `Add a language server`, which opens the `Servers` page of the
`Language Servers (LSP4IJ)` settings.

## Language servers in the status bar

The status bar of the IDE shows the icon of each language server of the current file, with a red mark on one which
failed, or `{}` if only other files have one. It is IntelliJ's own widget `Language Services`, which shows the language
servers of the IDE too, and which goes when there is no language server to show.

A click on it lists the language servers, with the version number which they report: first those of the current file, and
then those of other files.

![Language servers in the status bar](./images/LanguageServersInStatusBar.png)

* `Starting…`, `Installing…`, `Not installed` or `Failed` after the name tells the state of a language server which
  doesn't run. One which you stopped or disabled, or which stopped after its last file closed, isn't listed. One which
  too many failed starts disabled is listed as `Failed`.
* A click on a language server selects it in the [LSP console](#lsp-console). If it failed, its log shows, or its
  errors if it logged nothing since it started.
* The buttons of the selected language server restart it, and open its settings. One which isn't installed yet can't be
  restarted there, nor can one which runs and whose plugin doesn't let you stop it.

To hide the icon, turn `Language Services` off in the context menu of the status bar.

## LSP console

Although not directly useful to users in most cases, the Language Server console view is extremely valuable 
when we need to troubleshoot issues with the language servers.

The tree shows the language servers and, below each of them, its processes, with their state.

The `Info` tab of a process (since LSP4IJ 0.31.3) says what runs: its state, with its PID and the port of a socket, or how
often LSP4IJ restarted it after a crash. Why it ended is in a red box, with a link to the `Errors` tab, and how to install
a language server which isn't installed in a yellow one. Below are the command of a user-defined language server, as the
settings have it with its macros, the transport, the mappings, the name and version that the server reports, when it
started, and when it will stop because no open file needs it:

![The Info tab of a process of a language server](./images/LSPConsole_Info.png)

![The Info tab of a process which crashed, with the reason in a red box](./images/LSPConsole_InfoCrashed.png)

Its buttons, which the context menu of the process has too, depend on the state:

* `Restart`: stops the process if it runs, and starts it again.
* `Stop`: stops the process and disables the language server until you enable it again, or until the IDE restarts.
* `Enable and Start`: for a language server which is disabled.
* `Restart with Debug...`: restarts the process once with a debug port, see
  [Debug the language server of a plugin](#debug-the-language-server-of-a-plugin).

The `Info` tab of a language server lists its processes, whose names lead to them, and has the same setup:

![The Info tab of a language server, with its process](./images/LSPConsole_ServerInfo.png)

The `Trace` list of a process sets its trace level for this run only, and the tab says so while the settings have
another one. The level ends when the language server is stopped or restarted, also when it stops because no open file
needs it, and with the IDE. It stays when LSP4IJ starts a crashed language server again. A change of the level in the
settings replaces it.

### Debug the language server of a plugin

`Restart with Debug...` (since LSP4IJ 0.31.3) asks for a debug port, and whether the language server should wait for a
debugger before it runs, and restarts the language server with them:

![The dialog of Restart with Debug](./images/LSPConsole_RestartWithDebug.png)

The dialog starts with the values of the `Debug` tab of the [settings page](#language-servers-preferences), or with the
port 5005. They are for this one start: nothing is saved, and no later start has them, not even the one after a crash.
The `Info` tab shows the port while the process runs with it, so that you can attach a debugger, as with a
`Remote JVM Debug` run configuration of IntelliJ IDEA.

It is there once the language server has started, and only for one which its plugin starts with
[JavaProcessCommandBuilder](./DeveloperGuide.md#processstreamconnectionprovider), as no other one uses the port. Add the
debug options to the command of a [user-defined language server](./UserDefinedLanguageServer.md#debug-tab) instead.

### Tabs of the LSP console

The LSP console shows the settings, and doesn't change them: `Edit Settings...` opens the language server on the
[settings page](#language-servers-preferences), as to set the trace level which lasts, in the `Debug` tab. The context menus of the
language server and of its processes have it too.

The console of a process has three more tabs, whose tooltips say what is in them (since LSP4IJ 0.31.3, before that
`LSP Trace` was called `Traces`, and `Server Log` was called `Logs`):

* `LSP Trace`: the messages between the IDE and the language server, and the output of its installation.
* `Server Log`: what the language server itself writes: its log messages, its own trace and its standard error.
* `Errors`: the errors of the other two tabs, and why the language server didn't start or stopped unexpectedly.

While the trace of a language server is off, its empty `LSP Trace` tab says so, with an `Enable trace` link, which sets
its trace to verbose, for this run only (since LSP4IJ 0.31.3, before that it changed the settings).

In verbose mode, the messages can be expanded for more details:

![The tab LSP Trace of the LSP console](./images/LSPConsole.png)

A message of the language server that LSP4J can't parse, such as a notification whose params don't have the type that
LSP gives them, is shown in the traces too, as `Received notification '...' that could not be parsed.`, followed by
the error, such as `Issue: Message could not be parsed. java.lang.NumberFormatException: Expected an int but was ...`.

The trace level is sent to the language server too, when it starts and when the level changes (with `$/setTrace`), as
VS Code does with its `trace.server` setting: a language server that reports its own trace, with
[$/logTrace](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#logTrace),
starts or stops doing so. Its trace shows in the `Server Log` tab, as `[Trace - HH:mm:ss] message`.

If the language server logs messages via [window/logMessage](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#window_logMessage), you can see them in the `Server Log` tab:

![The tab Server Log of the LSP console](./images/LSPConsole_Logs.png) 

The `Errors` tab gathers the errors:

* the responses with an error, and the messages that LSP4J can't parse, from the traces, so only when the trace level
  isn't `off`. The answer to a request that was cancelled (`RequestCancelled`, `ServerCancelled`) or whose document
  changed (`ContentModified`) is no error: requests are cancelled all the time while you type.
* the messages of type `Error` that the language server logs with `window/logMessage`. What its process writes to its
  standard error shows in red in the `Server Log` tab only, since a language server that talks LSP over its standard
  output logs everything there.
* the exceptions of the language server, such as the one that kept it from starting.

The exception of a language server which doesn't start, or which stops unexpectedly, is in the `Errors` tab only. The
other tabs lead to it with a `See Errors` link (since LSP4IJ 0.31.3): an empty one says why it is empty, as *No log
messages from this language server. See Errors.*, and one which has something gets one line after the last messages of
the language server, as *The server was stopped unexpectedly. See Errors.*

![The tab Server Log of a language server which stopped unexpectedly, with a link to its errors](./images/LSPConsole_ServerEnd.png)

Each tab shows how many traces, log messages or errors it got, as `LSP Trace (12)`. Clearing a tab sets its number back
to 0.

The context menu of a process also has `Disable`, `Edit Settings...`, and `Copy Start Command`, which copies the command
which started it. Since LSP4IJ 0.31.3, the actions which change the setup, as to delete, export or install a language
server, are only on the [settings page](#language-servers-preferences). The `+` in the title bar of the LSP console
still creates one:

![LSP console actions](./images/LSPConsoleActions.png)

Each language server of the tree shows its state after its name, in grey, such as `[started]`, `[1/2 started]`,
`[starting]`, `[crashed]`, `[stopped]` or `[disabled]`, and `[disabled after 20 failed starts]` when too many failed
starts switched it off. Hovering over it shows its name and id, the name and version that the server reports in its
response to [initialize](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#initialize)
when it reports them, whether it is enabled, and why not, the number of its instances, and the error of an instance which
failed:

![LSP console tooltips of a language server, with its name and version, and of its process](./images/LSPConsoleServerInfo.png)

Below it, each instance of the language server shows its state, and how LSP4IJ talks to it, in grey: `[stdio]`, or its
socket, such as `[accept on port 5008]`. Hovering over an instance shows its root, when the language server has
[several instances](./UserDefinedLanguageServer.md#several-language-server-instances), its state, the connection, when
it started, the PID and the command of its process, and its error.

A language server that is switched off, as by `Stop` or by too many failed starts, offers `Enable and Start` in the
context menu of its node, and of each instance that is switched off, in place of `Restart`. It switches the language
server, or that instance, on again, and starts it.

While IntelliJ indexes, as when a project opens, no language server starts for the file which you select: it starts once
IntelliJ has indexed. Until then the LSP console shows `[Waiting for indexing…]` behind its name (since LSP4IJ 0.31.3).

The client configuration of a user-defined language server lets it start at once, so that its diagnostics, hover and
completion are there while IntelliJ still indexes:

```json
{
  "startWhileIndexing": true
}
```

The language server and the indexing then share the CPU. In a measurement with 15,000 files, the indexing took as long as
before on 8 cores, and about a third longer on 4 cores. A plugin can let its own language server start at once with
[canStartServerWhileIndexing](./LSPApi.md#lsp-client-features).

### Disable a language server

`Stop` switches a language server off until the IDE restarts. To keep it off, as for a language server that serves all
the `*.yaml` files of every project when you want it for a few, use `Disable` in the context menu of the language server
or of one of its instances:

 * `In All Projects`: the language server stops in every open project, and doesn't start in any project.
 * `In This Project`: the language server stops in this project, and doesn't start in it.

The language server then doesn't start, also not when you open a file that it serves, and it stays off after a restart
of the IDE. The LSP console shows it as `[disabled]`, and hovering over it tells where: `Disabled in all projects` or
`Disabled in this project`. An item of `Disable` is grayed out where its own scope disables the language server already:
`In This Project` stays available while the language server is disabled in all projects, so that it stays off in this
project once you enable it in all projects again. A language server whose plugin doesn't let you stop it has no
`Disable`.

![The context menu of a language server which is disabled in this project, with Enable and Start, and Disable, whose In This Project is grayed out](./images/LSPConsoleDisable.png)

`Enable and Start`, in the LSP console or in the notification of too many failed starts, switches it on again, in all
projects and in this one, and starts it. `Enabled in all projects` and `Enabled in this project` at the top of its
[settings](#language-servers-preferences) switch it off or on in one scope.

### Language Server Installation

If the language server defines an [installation procedure](./DeveloperGuide.md#install-language-server), you can use the following actions
from the toolbar and from the context menu in `Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers`:

![Install actions](./images/InstallActions.png)

 * `Install if Needed`: Checks if the server can start. Installs it only if necessary.
 * `Reinstall`: Forces a full reinstall, even if the server is already working.

## Settings

### Language Servers preferences

The page `Settings | Languages & Frameworks | Language Servers (LSP4IJ)` links to the settings of LSP4IJ. Before LSP4IJ
0.31.3, it was the list of the language servers, which is now the page `Servers` below it:

![The links of the settings page Language Servers (LSP4IJ)](./images/LanguageServersSettings.png)

The page `Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers` allows power users
to manage language servers (add, remove, import, export, install/reinstall, and copy configured start commands),
and to configure mappings, language servers debugging and tracing:

![Language Server preferences](./images/LanguageServerPreferences.png)

At the top of the page of a language server, a user-defined one or one of a plugin alike, `Enabled in all projects` and
`Enabled in this project` switch it off or on, as [Disable](#disable-a-language-server) of the LSP console does. A
language server runs only where both are checked. `Apply` stops a language server that you switch off, and starts one
that you switch on again for the open files that it serves. Both are grayed out for a language server whose plugin
doesn't let you stop it. `Enabled in all projects` is saved in the settings of this IDE, in a file of its own which
isn't synced to your other IDEs, and `Enabled in this project` in the workspace file of the project,
`.idea/workspace.xml`, which IntelliJ keeps out of version control: disabling a language server in a project you share
doesn't disable it for the others.

The toolbar and the context menu have the actions for the setup, most of which the LSP console had too before
LSP4IJ 0.31.3:

* `New Language Server...` / `Delete Server` (`Delete Servers` when several are selected): Create or delete user-defined
  language servers. Delete asks first, naming the language servers; a language server of the project asks whether its
  folder is removed for everybody who uses the project.
* `Import...`: Import an extracted custom template folder (containing `template.json`) into the New Language Server dialog.
* `Export Server` / `Export Servers` and `Export All`: Export selected or all user-defined language servers to a `.zip` archive.
* `Install if Needed` and `Reinstall`: Run or force the server's installer (enabled once pending edits are applied).
* `Copy Configured Start Command`: Copy the configured start command with configured inputs and path macros resolved, while runtime placeholders (such as `${port}`) remain unresolved until the server starts (while `Copy Start Command` in the LSP console copies the resolved command of an already-running process).

The `Mappings` tab shows the file associations with the language server:

![Language Server preferences - Mappings](./images/LanguageServerPreferencesMappings.png)

The `Debug` tab allows to configure language servers debugging and tracing:

![Language Server preferences - Debug](./images/LanguageServerPreferencesDebug.png)

`Debug port` and `Suspend and wait for a debugger?` are shown for a language server which a plugin integrates: the
plugin starts it with them when it builds its command with
[JavaProcessCommandBuilder](./DeveloperGuide.md#processstreamconnectionprovider).
A [user-defined language server](./UserDefinedLanguageServer.md#debug-tab) is started by its own command, so its
`Debug` tab doesn't show them.

#### Compare with template

A user-defined language server created from a [template](./UserDefinedLanguageServer.md#using-template) copies the
values of the template once: a later LSP4IJ can improve the template, as with a new JSON Schema of its configuration,
and the language server keeps its copy. `Compare with template`, at the top of its page, next to the check boxes, shows
its values against those which the template has in this LSP4IJ, in the diff viewer of the IDE, for each of these parts
which differs, one after the other, in the order of the tabs:

* the mappings,
* the configuration and its JSON Schema,
* the initialization options,
* the client configuration,
* the installer.

The template is on the left, read only, and the page on the right: take over what you want with the arrows of the diff
viewer, or edit it there, and the page has it, which `Apply` saves, as any change of the page, and `Cancel` drops.
Nothing changes otherwise. The mappings are shown read only: change them in the `Mappings` tab. The command, the working
directory and the environment variables, which have your own paths, aren't compared. A language server which has the
values of its template says so in a message.

It works for language servers created by an earlier LSP4IJ too. The link is disabled, with a tooltip which says why, for
a language server whose template this LSP4IJ doesn't have, as one created from an imported template, and the page of a
language server created without a template doesn't have it.

#### Template updates

When the IDE starts, once the first project is open, LSP4IJ tells which of your language servers created from a
template have a template which a later LSP4IJ improved: one notification for each, as *The template of 'Go Language
Server' was updated in LSP4IJ 0.31.2*, with these actions:

* `Show changes` shows each value which the template changed, and which the language server doesn't have, in the
  three-way merge window of the IDE: the language server on the left, the template as it is now on the right, and in
  the middle the template as it was when the language server took it, where you make the result. Once you have
  accepted the result of each value, the language server has them, and takes the template as it is now as the one it
  took. Cancel a window and nothing is saved: the notification stays.
* `Apply` merges each value three-way and saves the result at once. The JSON values, the configuration, its JSON
  Schema, the initialization options, the client configuration and the installer, are merged key by key: a key which
  the template added is added, a key which only the template changed takes its value from the template, a key which you
  deleted stays deleted, and your own changes stay. The mappings are merged whole. A value which you and the template
  both changed, each in its own way, opens the merge window for that value only.
* `Ignore this version` tells nothing more until the template changes again. [Compare with
  template](#compare-with-template) still shows what differs.

The values are those which [Compare with template](#compare-with-template) compares: the command, the working
directory and the environment variables, which have your own paths, aren't updated. A language server created by LSP4IJ
0.31.0 counts as having taken its template from 0.31.0: it is told only of a change in a later release. A language
server created by an earlier LSP4IJ doesn't know what its template was, so it is told only of a change in a release
after 0.31.0, and only when the template has JSON keys which its values lack. It gets `Show changes` without `Apply`:
the merge window shows its own value in the middle, and on the right its value with the keys of the template which it
lacks, or the whole installer of the template if its own installer lacks some. A language server whose template this
LSP4IJ doesn't have, as one created from an imported template, isn't told anything.

A language server which a project shares in `.lsp4ij/lsp` is told of in its project instead, after each load of the
folder, and its update changes the files of the folder, which the team shares: see [Template updates of the language
servers of the project](./UserDefinedLanguageServer.md#template-updates-of-the-language-servers-of-the-project).

### Runtimes

Most language servers and debug adapters need a runtime, as Node.js or Java. Since LSP4IJ 0.31.3, the page
`Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Runtimes` lists those which yours need, and can
[download Node.js](#download-of-nodejs):

![The runtimes in the settings: Java is found, LSP4IJ downloaded a Node.js for two servers, a third one finds none, and Ruby is too old](./images/LSPRuntimes.png)

| Column    | Shows                                                                                                    |
|-----------|----------------------------------------------------------------------------------------------------------|
| `Runtime` | the name of the runtime                                                                                  |
| `Version` | the version which it prints                                                                              |
| `Needed`  | the versions which the servers support, as `>=22`, when their installer says it                          |
| `State`   | whether the servers can use it, see below                                                                |
| `Path`    | the full path of its program. For a shim of [mise](https://mise.jdx.dev/) or [asdf](https://asdf-vm.com/), it says so, with the program which the shim runs in this project |
| `Used by` | the language servers and debug adapters which need it                                                    |

A runtime has several rows when your servers find different programs, or need different versions. Its state is:

* `Found`: it runs.
* `Missing`: the `PATH` of the server doesn't find it.
* `Doesn't run`: its program is there, but fails, as a shim when no version is set for the project.
* `Too old` or `Too new`: it runs, but the server doesn't support this version. LSP4IJ still starts the server.
* `Not checked`: LSP4IJ can't tell, as when the server has no command yet.

The tooltip of a row says why a runtime can't be used.

The page of a language server shows its runtime too, below its check boxes, as `Node.js 22.11.0` or `Ruby 2.6.10 (Too
old)`. A click on it opens this list.

LSP4IJ runs each runtime to ask its version, in the background, as the server gets it: in the directory where the server
starts, with its environment variables and its `PATH`. A debug adapter is looked up in the directory of the project; a
run configuration can give it another one. `Refresh` looks everything up again, as after an installation. A new `PATH`
of your system shows only once the IDE restarts.

The list has the servers whose installer checks a runtime [before each start](./Installer.md#before-each-start), as
those of most templates do. When the installer of a server checks none, as when you added the server before its template
had a check, the list takes the one of the current template; the server starts as before. Below the list, the page names
the servers for which neither says a runtime: a native program needs none, and the installer of a plugin's server can be
known only once it starts.

For .NET, the list shows the newest runtime which is installed, and for Erlang the version of its emulator, as 16.1,
rather than the one of OTP.

#### Download of Node.js

Since LSP4IJ 0.31.3, you don't have to install Node.js yourself for the servers which need it: LSP4IJ can download it
from [nodejs.org](https://nodejs.org/). It always asks first, with the version and the size:

![The question before a download: the version of Node.js, its size, its folder and its license](./images/LSPRuntimesDownload.png)

It asks when:

* you select a Node.js in the list which is missing, doesn't run, or isn't supported, and click `Download Node.js…`.
* you click `Download Node.js…` in the notification which says that a server can't start since Node.js doesn't run. The
  server then starts again, once it is installed if its installation failed for lack of Node.js.
* you install a server, and Node.js is missing or not supported. When a server installs itself at its first start, the
  notification of the failed installation offers the download instead.

LSP4IJ takes the newest version with long-term support (LTS) which the server supports, checks its SHA-256 checksum, and
puts it into `~/.lsp4ij/runtime/nodejs`. Only the servers and the installers of LSP4IJ use it, and only when your own
Node.js is missing or not supported: yours comes first, as does one which the command of a server names by its path. The
`PATH` of your system stays as it is.

To remove it, select it in the list and click `Remove`. The question names the servers which use it. On Windows, stop
them first. LSP4IJ doesn't update it by itself: for a newer version, remove it, and download it again.

A server which you added before its template had a runtime check can't use it: apply the
[update of its template](#template-updates) first. The tooltip of its row says so.

There is no download when the project is in WSL, nor for a platform without an archive of Node.js, as Windows on 32 bits.
The one for Linux needs glibc, so it doesn't run on Alpine Linux.

### Configuration of a project

The `Configuration` tab of a language server which takes a configuration, as a user-defined language server does,
holds the JSON which LSP4IJ sends it with `workspace/didChangeConfiguration` and in its replies to
`workspace/configuration`. `All projects` and `This project`, above its editor, switch it between two configurations:

 * the configuration of all projects, saved in the settings of this IDE;
 * the configuration of this project, saved in the settings of the project, `.idea/LanguageServersSettings.xml`, which a
   team that commits `.idea` shares, as VS Code's `.vscode/settings.json`.

With `All projects` shown, a hint tells when this project has a configuration of its own. A user-defined language
server also gets [settings of `.vscode/settings.json`](#settings-of-vscodesettingsjson), between the two.

The configuration of a project is a JSON object, which the language server gets merged over the configuration of all
projects:

 * two objects are merged key by key, at every level;
 * any other value of this project, an array or `null` included, replaces the value of all projects;
 * a key which only one of them has is kept.

For instance, with this configuration for all projects:

```json
{
  "server": {"mode": "debug", "paths": ["lib"], "log": {"level": "info"}}
}
```

and this one for the project:

```json
{
  "server": {"paths": ["$PROJECT_DIR$/modules"], "log": {"file": "server.log"}}
}
```

the language server of the project gets:

```json
{
  "server": {"mode": "debug", "paths": ["/path/of/the/project/modules"], "log": {"level": "info", "file": "server.log"}}
}
```

A configuration of the project which is empty, or which has comments only (`//`, `/* */` or `#`), is none: the language
server gets the configuration of all projects, with the settings of `.vscode/settings.json`, if any. `Apply` refuses a configuration of the project whose value isn't an
object, such as `null`, an array or a word: clear it to use the configuration of all projects. A new project starts
without a configuration of its own.

Both configurations are read alike: their macros, such as `$PROJECT_DIR$`, are resolved for the project, and the JSON
Schema of the configuration, if it has one, checks both. `Expand JSON when configuration is sent to the server`, a
setting of the configuration of all projects which is on for a language server without settings, decides for both
whether their dotted keys are expanded: when it is on and a top-level key of a configuration has a dot, every dotted
key of that configuration is expanded into nested objects, so that `{"server.log.level": "debug"}` merges as
`{"server": {"log": {"level": "debug"}}}`. A configuration without a dotted top-level key is left as it is: in
`{"server": {"log.level": "debug"}}`, `log.level` stays a key of its own, and merges as one. With the setting off, a
dotted key of one configuration and the nested keys of the other don't merge either: `"server.mode"` and
`{"server": {"mode": ...}}` are two keys.

`Apply` of a change of either configuration, or of `Expand JSON when configuration is sent to the server`, sends the
merged configuration to the language servers which run, with one `workspace/didChangeConfiguration`, or restarts them,
as the language server asks; a change of the configuration of a project goes to the language servers of that project
only. So does a change of the shared file from outside, as a pull from version control. A configuration which isn't
valid JSON is not saved; one which a hand edit of the shared file has broken is left out, with a warning in the log and
a notification, once, which opens the settings of the language server.

The configuration of a project keeps its macros, such as `$PROJECT_DIR$` and `$USER_HOME$`, when the project opens
again, so that the shared file holds them rather than the paths of your computer. A path of the project or of your
home which you type in full is saved as you typed it until the project opens again, and is shown and saved with its
macro from then on. The directories above the project, and your own path variables, are not written back as macros,
since another member of the team may not have them: `$PROJECT_DIR$/..` is shown and saved as an absolute path once the
project opens again.

Before you share the file, mind that:

 * the file keeps the settings of each language server by its id, which is the same in each IDE for the language
   servers of plugins. A [user-defined language server](./UserDefinedLanguageServer.md) has an id of its own in each
   IDE, also one created from the same template, so its settings store too the id of its template and its name. In an
   IDE where no language server has their id, another member's, or yours once you removed that language server, they
   apply to the only user-defined language server created from that template, or else, without one, to the only
   user-defined one of that name, unless that language server has settings of its own in the file: the settings of a
   language server which you removed apply to the one which you create again from the same template, or with the same
   name. The file keeps the id which it stores. When several language servers match, the settings apply to none of
   them, and a notification names them, once, with `Apply to <name>` for each: the one which you choose is kept in
   `.idea/workspace.xml`, which IntelliJ keeps out of version control, for your IDE only. The settings which an earlier
   LSP4IJ saved, by the id alone, get the template and the name of their language server when the IDE which saved them
   opens the project, and its next save of the project writes them;
 * the same file also holds the `Debug` tab of each language server: its debug port, `Suspend and wait for a debugger?`,
   `Trace` and error reporting, which are your own choices.

#### Settings of `.vscode/settings.json`

A [user-defined language server](./UserDefinedLanguageServer.md) also gets the settings which the
`.vscode/settings.json` of the project has for it, in the folder of the project. LSP4IJ reads the file, with its
comments and trailing commas, and never writes it. From the lowest to the highest, a language server gets:

 1. the configuration of all projects;
 2. the settings of `.vscode/settings.json`;
 3. the configuration of this project.

For a language server which the project shares in `.lsp4ij/lsp`, the `settings.json` of its folder is written for it in
LSP4IJ, and wins over `.vscode/settings.json` too; the configuration of this project wins over both.

LSP4IJ uses the file only in a project which you trust, as a setting can name a program which the language server runs.
It reads the file again when it is saved, created or deleted, and sends the new configuration to the language servers
whose configuration that changes. A file which isn't valid JSON is left out, with a warning in the log: the language
servers keep the settings which they had of it.

A language server gets only the settings of its own sections: the first part of the keys which the JSON Schema of its
configuration, or one of its configurations, has. With `gopls` in one of them, for instance, it gets `"gopls": {...}`
and `"gopls.formatting.gofumpt"`, and nothing of `editor`. If a language server gets nothing of the file, and reads its settings
from a section which LSP4IJ doesn't know, add the empty section to its configuration, as `{"gopls": {}}`. ESLint and
Stylelint get nothing for now: their configurations in LSP4IJ don't have the sections `eslint` and `stylelint` of
VS Code, and the servers wouldn't read them there. Sections of VS Code itself, as `editor`, `files` or `problems`, are
never sent. Of its sections:

 * a dotted key and nested objects are the same setting, also with `Expand JSON when configuration is sent to the
   server` off: `"server.log.level"` of the file replaces `{"server": {"log": {"level": ...}}}` of the configuration of
   all projects;
 * a dotted key which is inside an object, as `"ui.semanticTokens"` of `gopls`, stays one key, as in VS Code. gopls reads
   only the last part of such a name, so `"staticcheck"` of the file replaces `"ui.diagnostic.staticcheck"` of the
   configuration;
 * `${workspaceFolder}` is replaced by the folder of the project. A setting with another variable, such as `${env:HOME}`
   or `${config:...}`, is left out, as only VS Code and its extensions know its value. The macros of IntelliJ, such as
   `$PROJECT_DIR$`, aren't resolved in this file;
 * the settings of a language, in a block such as `"[typescript]": {...}`, are left out: they are for the editor of
   VS Code.

The `Configuration` tab tells when the file has settings for the language server, and whether they or the configuration
which the tab shows win. The link `.vscode/settings.json` there opens the file. `Don't use in this project`, there or
in the notification which LSP4IJ shows once per project, turns the file off for all the language servers of the project,
at once and without `Apply`, and `Use in this project` uses it again. Your choice is kept in `.idea/workspace.xml`, for
your IDE only:

![The Configuration tab of a language server which gets settings of .vscode/settings.json](./images/LanguageServerVSCodeSettings.png)

### Files served twice

IntelliJ IDEA 2026.3 has a language server client of its own, configured in
`Settings | Languages & Frameworks | Language Servers`. When a language server of that page and a language server of
LSP4IJ are both enabled for a file, both serve it, and you see each diagnostic, completion item and hover twice. The
editor of the file then warns: "This file is served twice: by 'X' of LSP4IJ, and by 'Y' of IntelliJ's Language
Servers settings. Disable one of them to avoid duplicate results." Its links open the `Servers` page of LSP4IJ and
the `Language Servers` settings, and `Don't show again` turns the warning off. The language servers that other plugins
add to IntelliJ's page aren't checked.

### LSP CodeLens

The standard preference page under `Preferences | Inlay Hints` allows to configure `LSP Codelens`:

![LSP CodeLens settings](./images/LSPCodeLensSettings.png)

You can configure LSP CodeLens on the `Top`:

![LSP CodeLens settings - Top](./images/LSPCodeLensSettingsTop.png)

or configure LSP CodeLens on the `Right`:

![LSP CodeLens settings - Right](./images/LSPCodeLensSettingsRight.png)

A language server can also show its code lenses at the end of their line by default, which doesn't push the code down.
The client configuration of a user-defined language server says so with `codeLens.position`, `top` (the default) or
`right`:

```json
{
  "codeLens": {
    "position": "right"
  }
}
```

A plugin says so by overriding `getAnchor` of its `LSPCodeLensFeature` (see [LSP CodeLens Feature](./LSPApi.md#lsp-codelens-feature)).
A position chosen in the preferences above comes first.

### LSP Inlay Hints

`Settings | Editor | Inlay Hints` has two entries for each language that a language server is mapped to, and always for
`Plain text` and, when the TextMate plugin of the IDE is enabled, for `textmate`, in the group `Other`: `Language Server
Hints (LSP4IJ)` and `Language Server Colors (LSP4IJ)`. Each checkbox turns the inlay hints, or the color previews, of
the language servers that are connected through LSP4IJ on or off, for the files of its language. The entries under
`textmate` are for all files that are highlighted by a TextMate bundle, and those under `Plain text` also for other
files whose type has no language of its own in the IDE. So the files of a language server which is mapped to a file name
pattern can have their entries there.

IntelliJ cuts each part of an inlay hint's label that is longer than 30 characters. A language server whose inlay hints
fill a line, as type hints after each variable, can also limit the length of the inlay hints of a line, all together,
as VS Code's `editor.inlayHints.maximumLength` does: the hint which goes over the limit is cut with `…`, its tooltip
shows its whole label, and the next hints of the line aren't shown. The client configuration of a user-defined language
server says so with `inlayHint.maximumLength`, 0 (the default) for no limit:

```json
{
  "inlayHint": {
    "maximumLength": 43
  }
}
```

43 is VS Code's default. A plugin says so by overriding `getMaximumLength` of its `LSPInlayHintFeature` (see
[LSP InlayHint Feature](./LSPApi.md#lsp-inlayhint-feature)).

## Structure View

The Structure View displays the file outline using LSP [textDocument/documentSymbol](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentSymbol):

![LSP Structure View](./images/structure-view/LSPStructureView.png)

### Filters

You can filter symbols by [SymbolKind](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#symbolKind) 
(Class, Method, Field, etc.) using the filter dropdown.

Show all symbols:

![Show all symbols](./images/structure-view/LSPStructureViewShowAll.png)

Hide specific symbol types (e.g., constants):

![Hide constants](./images/structure-view/LSPStructureViewHideConstant.png)

## Actions

### Formatting

The LSP formatting support can be done with the standard `Reformat Code` and `Reformat File` actions.

A language server doesn't format a file which matches a `Do not format` pattern of
`Settings | Editor | Code Style | Formatter`, also when `Reformat code` runs before a commit. Server-side on-type
formatting doesn't check these patterns.

### Find Usages

The following LSP features are integrated with the standard `Find Usages` menu (provided they're supported by the underlying language server): 

* [Declarations](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_declaration)
* [Definitions](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_definition)
* [Type Definitions](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_typeDefinition)
* [References](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_references)
* [Implementations](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_implementation)

![Find Usages menu](./images/find-usages/FindUsagesMenu.png)

![Find Usages result](./images/find-usages/FindUsagesResult.png)

A declaration or a definition is listed once: a reference or a type definition at the same place isn't listed again.
When Find Usages searches an element of a language plugin, such as a Scala class with the Metals language server, a
reference that both the plugin and the language server find is listed once, in the group of the plugin's usage, such as
`Method call`.

### Refactoring

#### From the Refactor menu

If the language server offers refactorings, as code actions of the kind `refactor`, `LSP Refactorings…` shows them for
the selection, or at the caret, by their kind, as `Extract` and `Inline`. It is in the `Refactor` menu, in the `Refactor`
menu of the editor's context menu, and in `Refactor This`. The refactorings are among the intentions of `Alt+Enter` too.

A refactoring which the language server disabled is marked as not available here: choose it to see the reason.

#### On file operation

If the language server can support [workspace/willRenameFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_willRenameFiles), when a file is
renamed inside IntelliJ IDEA, LSP4IJ can consume it and applies the `WorkspaceEdit`
to apply some refactoring.

## Linked Editing Range

If the language server supports [textDocument/linkedEditingRange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_linkedEditingRange),
typing in a range which it links to others, such as the declaration of a local variable, edits the others too, such as
the variable's uses.

Linked editing is off by default. Turn it on with `Edit linked ranges together, such as a variable's declaration and its uses`
in `Settings | Editor | General | Smart Keys`, under `Language Servers`:

![Linked editing setting](./images/LSPLinkedEditingSettings.png)

In this [Ecstasy](https://github.com/xtclang/) file, the language server links the declaration of `total` with its two uses: typing `sub` in the
declaration renames all three to `subtotal`, and one undo reverts them together.

![Linked editing in action](./images/lsp-support/textDocument_linkedEditingRange.gif)

## Copy LSP Qualified Name

`Copy LSP Qualified Name` copies the name which the language server gives the symbol at the caret in the whole project,
such as `App\Service\Mailer::greet` for a PHP method, to search for it, or to name it in an issue or a chat. It is
available if the language server supports [textDocument/moniker](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_moniker),
below `Copy Reference` in `Copy / Paste Special` of the editor's context menu, and in the `Edit` menu.

Here it copies the name of a method which is called, with [php-lsp](https://github.com/jorgsowa/php-lsp), a PHP language
server:

![Copy LSP Qualified Name in the context menu of a call of the method greet](./images/LSPCopyQualifiedName.png)

A hint says when the name is there, as the language server is asked for it in the background:

![The hint says that App\Service\Mailer::greet has been copied](./images/LSPCopyQualifiedNameCopied.png)

IntelliJ's own `Copy Reference` copies the file and the line of the caret here, `src/Checkout.php:13`.

## Semantic Tokens support

LSP4IJ supports [LSP Semantic Tokens](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_semanticTokens):
the colors that a language server gives to the tokens of a file, such as a function, a parameter or a deprecated symbol,
on top of the colors of the file's own highlighting (TextMate, or the highlighting of a plugin's language).

 * The colors stay while the language server computes new ones, and when it answers with an error or cancels the request:
a file doesn't lose its colors because its language server is busy or can't parse it for a moment. A cancelled request
is asked again by the next highlighting, and one answered with an error by the next edit of the file, or the next
`workspace/semanticTokens/refresh` of the language server.
 * A `workspace/semanticTokens/refresh` of the language server restarts the highlighting of its files open in an editor
within 300 ms, without an edit, so that their new colors show.
 * A language server that has semantic tokens for a range only, and not for the whole file, gets a range request for the
whole file.
 * A language server that has `textDocument/semanticTokens/full/delta`, as rust-analyzer and clangd do, is asked after an
edit for the changes of its tokens since its last answer, instead of all the tokens of the file.
 * When a file opens, and the colors of the whole file take more than 100 ms, a language server that also has semantic
tokens for a range, as rust-analyzer, gopls and the TypeScript Language Server do, is asked for the visible part of the
file too, whose colors show first. The colors of the whole file replace them when they come.
 * With several language servers that have semantic tokens for a file, the file shows the colors of one of them: the
first in the order of their mappings which has some. If a language server before it fails, the file keeps its colors.

What is not supported yet:

 * Asking for the visible range again when the editor scrolls before the colors of the whole file come, and partial
results ([#2244](https://github.com/redhat-developer/lsp4ij/issues/2244)).
 * Merging the tokens of several language servers of a file.

To turn off the semantic tokens of a user-defined language server, set `semanticTokens.enabled` to `false` in its client
configuration:

```json
{
  "semanticTokens": {
    "enabled": false
  }
}
```

A plugin turns off the semantic tokens of its language server by overriding `isEnabled` of its `LSPSemanticTokensFeature`
to return `false` (see [Disable a given LSP Feature](./LSPApi.md#disable-a-given-lsp-feature)). Either way, the files then
show only the colors of their own highlighting.

### Custom token types and modifiers

A language server may send custom token types and modifiers besides the standard ones. LSP4IJ colors `label`,
TypeScript's `member`, SourceKit's `identifier`, and the custom types that the VS Code extensions of rust-analyzer and
jdtls declare as specializations of a standard type, as that type, jdtls's `annotation` as a decorator (see
[the mappings](./LSPSupport.md#DefaultSemanticTokensColorsProvider)).

The client configuration of a user-defined language server declares its other custom types and modifiers, as its
VS Code extension does in `contributes.semanticTokenTypes`, so that the entries can be copied from there:

```json
{
  "semanticTokens": {
    "customTokenTypes": [
      {"id": "keywordCall", "superType": "function"},
      {"id": "keywordName", "superType": "function", "declaration": true},
      {"id": "controlFlow", "keyword": true, "textAttributesKey": "DEFAULT_KEYWORD"}
    ],
    "customTokenModifiers": [
      {"id": "constant", "superModifier": "readonly"}
    ]
  }
}
```

 * A custom type gets the colors of its `superType`, a standard type or another custom type, and behaves as it does:
as an identifier, which Ctrl+hover underlines and Ctrl+click navigates from, a type, a keyword, or none of them, as a
comment or an operator.
 * `identifier`, `declaration`, `type` and `keyword` say otherwise. A type which is always a `declaration` is colored as
the declaration of its super type, as a function declaration. A token of any other type is a declaration when it has the
modifier `declaration` or `definition`.
 * `textAttributesKey` gives the type the colors of a text attributes key, as `DEFAULT_KEYWORD`, rather than those of its
super type.
 * A custom type that the language server declares replaces LSP4IJ's built-in one of the same name.
 * A token with a custom modifier is taken to have its `superModifier` too: a variable with the modifier `constant` above
is colored as a readonly variable, and one whose super modifier is `deprecated` is struck through.

A plugin declares them by overriding `getCustomSemanticTokenTypes` and `getCustomSemanticTokenModifiers` of its
`LSPSemanticTokensFeature` (see [Custom token types and modifiers](./LSPApi.md#custom-token-types-and-modifiers)).

### Semantic tokens on top of syntax highlighting

LSP4IJ tells a language server, with the client capability `augmentsSyntaxTokens`, whether its semantic tokens color
the files on top of their own syntax highlighting, so that it can leave out the tokens which add nothing to it, as
keywords, strings and comments. By default, it says `true` when each file association of the language server is to a
language or a file type with its own syntax highlighting, as a TextMate grammar gives, and leaves it unset otherwise, as
for a file name pattern, whose files can be plain text: a plain text file, which only the semantic tokens color, would
lose those colors.

The client configuration of a user-defined language server sets it:

```json
{
  "semanticTokens": {
    "augmentsSyntaxTokens": true
  }
}
```

A plugin sets it by overriding `getAugmentsSyntaxTokens` of its `LSPSemanticTokensFeature`.

### Language Server coloration

LSP4IJ provides default colors for semantic tokens, configurable in `Editor / Color Scheme / Language Server`:

![Semantic tokens color settings](./images/LSPSemanticTokensColorPage.png)

You can see the mapping between token types/modifiers and IntelliJ's TextAttributeKey on the color settings page (e.g., Class declaration)
in [DefaultSemanticTokensColorsProvider](./LSPSupport.md#DefaultSemanticTokensColorsProvider) section.

### Semantic Tokens Inspector

The `Semantic Tokens Inspector` allows you to understand semantic coloring via LSP semantic tokens support. You can open the inspector
with the menu `View / Tool Window / Semantic Tokens Inspector`:

![LSP Semantic Tokens Inspector Menu](./images/LSPSemanticTokensInspectorMenu.png)

Once the inspector is open, it tracks all calls to semantic tokens. 
If a file must be colored via semantic tokens, it appears in a tab of the inspector 
and must display information on the TextAttributeKeys to use and the token types / modifiers decoded
that you can select in the left panel via the checkboxes:

![LSP Semantic Tokens Inspector](./images/LSPSemanticTokensInspector.png)

Below the checkboxes, the left panel shows the answer that the tokens of the selected file come from: the name of the
language server, its legend (the token types and modifiers that the answer refers to), and the data of the answer, a
line per token of its five integers, for the first 1000 tokens:

* the line, relative to the line of the previous token;
* the character, relative to the start of the previous token on the same line, and to the start of the line otherwise;
* the length;
* the type, an index of the legend's token types;
* the modifiers, a bitset of the legend's token modifiers: `3` is the first and the second.

### Troubleshooting

If the `Semantic Tokens` doesn't show the expected result, please check that:

 * show in the [LSP console](#lsp-console) that your language server reports 
LSP request `textDocument/semanticTokens/full` (or `textDocument/semanticTokens/range`)
 * uses the [Semantic Tokens Inspector](#semantic-tokens-inspector) to understand more how the 
file content is tokenized. Problem could come if LSP4IJ doesn't support some token types / modifiers.

## Show Problem in Project View

When language server reports some diagnostics for a given file with `error severity`, the `file from the project view
is highlighted as an error`:

![Problem in Project View](./images/LSPProblemInProjectView.png)

Since LSP4IJ 0.30.3, the `Project Errors` tab of the `Problems` window lists these errors too, with their line, for the
open files and for the closed files that the language server reports diagnostics for. An error leaves the tab when the
language server reports the file without it, when the file closes, and when the language server stops. A client that
overrides `LSPDiagnosticFeature#canReportProblem` to return `false` for a file keeps its errors out of both.

## Inspections

You can click on `Inspect Code...` hyperlink available on the `Project Errors` from the `Problems` view to
show all LSP diagnostics errors of your project in the `Language Servers` local inspection tool:

- from opened files.
- from closed files, if your language server support it.

![Inspect Code...](./images/LSPInspectCode.png)

## Notebooks

Since LSP4IJ 0.31.0, a language server which supports notebooks can report its diagnostics in the cells of a Jupyter
notebook (`.ipynb`).

A notebook is a file made of *cells*: code cells, which you can run one by one, and Markdown cells, for text. A
language server that supports
[notebook documents](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#notebookDocument_synchronization)
receives each cell, and knows that they belong together: a function defined in one cell is known in the next ones.

LSP4IJ shows the **diagnostics** (errors and warnings) of the language server in the cells. The other features of the
language server, such as completion and the documentation shown on hover (`textDocument/hover`), are not available in
notebooks: see [Notebook Document Synchronization](./LSPSupport.md#notebook-document-synchronization).

The example below uses Python with [basedpyright](https://docs.basedpyright.com/). It needs IntelliJ 2025.3 or later.

### 1. Install the IDE plugins

In `Settings | Plugins`, check that these plugins are installed, and install the missing ones from the `Marketplace`
tab. These plugins are free; the Python plugin needs an IntelliJ IDEA Ultimate subscription, Python Community Edition
doesn't:

* [Notebook Files](https://plugins.jetbrains.com/plugin/24880-notebook-files)
* [Jupyter](https://plugins.jetbrains.com/plugin/22814-jupyter), which opens `.ipynb` files as notebooks
* [Python Community Edition](https://plugins.jetbrains.com/plugin/7322-python-community-edition), or
  [Python](https://plugins.jetbrains.com/plugin/631-python) with an IntelliJ IDEA Ultimate subscription

IntelliJ IDEA 2025.3 and 2026.1 bundle Notebook Files and Jupyter, also without an Ultimate subscription. IntelliJ
IDEA Community, and IntelliJ IDEA from 2026.2 on, don't.

The Python plugin is needed too: without it, the IDE doesn't know that the code cells contain Python, and basedpyright
gets none of them to check.

Restart the IDE if it asks for it.

### 2. Add the language server in LSP4IJ

Open the [New Language Server dialog](./UserDefinedLanguageServer.md#new-language-server-dialog), choose the
[basedpyright](./user-defined-ls/basedpyright.md) template, and click `OK`. The template:

* maps Jupyter notebooks, with the file name pattern `*.ipynb`: a mapping of `*.py` files or of the Python language
  doesn't match notebooks;
* maps Python files too, with `*.py` and `*.pyi`: as the Python plugin supports them already, remove these two patterns
  in its `Mappings` tab, or basedpyright checks Python files a second time, with duplicate diagnostics, completion and
  hover;
* sets the `Initialization Options` of its `Configuration` tab to `{"disablePullDiagnostics": true}`: without it,
  basedpyright reports no diagnostics in notebooks, as LSP4IJ doesn't pull the diagnostics of cells.

When you open a notebook the first time, LSP4IJ starts the `basedpyright-langserver` on the PATH of the IDE, or, if
there is none, installs basedpyright with npm, which needs [Node.js](https://nodejs.org/). To install it yourself
instead, with [Python](https://www.python.org/downloads/) installed, run `pip install basedpyright` in a terminal before
you open the notebook, or `pipx install basedpyright` or `uv tool install basedpyright` if `pip` fails with
`externally-managed-environment`, as with the Python of Homebrew or Debian.

If you already have a language server for basedpyright, add the file name pattern `*.ipynb` in its `Mappings` tab and
the initialization options above in its `Configuration` tab, rather than adding another one.

### 3. Try it

1. Create a Jupyter notebook in your project, with `New | Jupyter Notebook` in the Project view.
2. In the first cell, type:

   ```python
   def add(a: int, b: int) -> int:
       return a + b
   ```

3. Add a second code cell and type:

   ```python
   add(1, "two")
   ```

basedpyright underlines `"two"`: it is a `str`, and `add` expects an `int`. You don't need to run the cells, to
start a Jupyter server, nor to select a Python interpreter for the notebook.

![Diagnostic in a notebook cell](./images/notebook/NotebookCells.png)

Move the mouse over the underlined code to read the message of the diagnostic, which says that it comes from
basedpyright:

![Message of the diagnostic](./images/notebook/NotebookDiagnostic.png)

If nothing is underlined, check in the [LSP console](#lsp-console) that `basedpyright` is started, then set its trace
to `verbose` and look at what LSP4IJ sends when you open the notebook:

* `textDocument/didOpen` for the `.ipynb` file: check the plugins of step 1 and the mapping of step 2.
* `notebookDocument/didOpen` with empty `cells`: check the plugins of step 1.
* `notebookDocument/didOpen` with your cells: check the initialization options of step 2. LSP4IJ also logs a warning in
  `idea.log` when a language server supports pull diagnostics.

### Which language servers support notebooks?

A language server must declare the `notebookDocumentSync` capability to receive notebooks.
For instance, [basedpyright](https://docs.basedpyright.com/) and [Ruff](https://docs.astral.sh/ruff/editors/) declare
it for Python cells. A language server without it receives the `.ipynb` file as a text document. LSP4IJ has a
[template](./UserDefinedLanguageServer.md#using-template) for basedpyright, but none for Ruff yet.
