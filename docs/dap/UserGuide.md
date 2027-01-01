# Debug Adapter Protocol

LSP4IJ provides [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/) support. 
You can read [the DAP Support overview](./DAPSupport.md), describing which DAP features are implemented, and how.
If you need to customize the DAP support you can [register your DAP server with extension point](./DeveloperGuide.md).

The DAP support is available with the `Debug Adapter Protocol` run/debug configuration type:

![DAP Configuration Type](./images/DAP_config_type.png)

A run configuration of this type uses a debug adapter (a DAP server) of
`Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol` (see [DAP settings](#dap-settings)).
After choosing the debug adapter and the file in the [DAP configuration type](#dap-configuration-type), you can debug
your file.

Here is an example with `JavaScript debugging`, which uses the [VSCode JS Debug DAP server](./user-defined-dap/vscode-js-debug.md):

![DAP Configuration Type](./images/DAP_debugging_overview.png)

## DAP Configuration Type:

A DAP run configuration has what belongs to one debug session, and refers to a debug adapter of the
[DAP settings](#dap-settings) for the rest. Its editor is the one of the Application and Gradle run configurations:
a short form with what every run configuration needs, and, under `Modify options`, what only some need, which shows
once you add it, and while it has a value:

![DAP run configuration](./images/DAP_run_configuration.png)

The short form:

- `Debug adapter`: the debug adapter to debug with, with `Edit…`, `New…` and `Import…`, see [Debug adapter](#debug-adapter).
- `Debug Mode`: `Launch` or `Attach`, with the `Address` and the `Port` of an attach under `Attach`, see
  [Debug Mode](#debug-mode) and [Attach](#attach).
- `Debug configuration:`: the debug configuration of the debug adapter which the run configuration uses in its debug
  mode, see [Predefined configurations](#predefined-configurations).
- `Command`: the command which starts the debug adapter, read only, when the run starts it, see
  [Debug adapter](#debug-adapter).

`Modify options`, at the top right, lists the options which the run configuration can have, with a check mark at
those which it shows, and a hint below them of the selected one:

![Modify options](./images/DAP_run_configuration_modify_options.png)

- `Working directory`, under `Operating System`, and `File`, under `Debug`: where the debug adapter runs, and what it
  runs or debugs, see [Working directory and file](#working-directory-and-file).
- `DAP parameters`, under `Debug`: the DAP parameters which the client sends, with `Edit DAP parameters`, which gives
  the run configuration its own copy of them, see [DAP parameters](#dap-parameters).
- `Trace`, under `Debug`: whether the `DAP Trace` tab shows the DAP messages, see
  [DAP server traces](#dap-server-traces).
- `Allow multiple instances`, under `Operating System`, and, under `Before Launch`,
  `Open run/debug tool window when started`, `Focus run/debug tool window when started`,
  `Show the run/debug configuration settings before start` and `Add before launch task`: the platform's options, as
  other run configurations have them. They replace the check boxes `Allow multiple instances`, `Activate tool window`,
  `Focus tool window` and `Show this page` of earlier versions.

A new run configuration shows the short form only. The editor shows an option once you add it, and when the run
configuration has a value for it: a working directory or a file, DAP parameters of its own, or a trace other than
`off`. Removing an option, with its entry in `Modify options`, removes its value, as emptying its field does: the
working directory or the file is empty, the run configuration uses the DAP parameters of its debug configuration
again, and the trace is `off`. A run configuration is stored as before: one which an earlier LSP4IJ stored opens with
the options which it has a value for.

A plugin whose debug adapter has an editor of its own, which its factory gives (see
[the developer guide](./DeveloperGuide.md#the-editor-of-a-run-configuration)), shows that editor instead.

The command of the debug adapter, its environment variables, how the client waits for it, its mappings and its
installer belong to the debug adapter, in the [DAP settings](#dap-settings): a change there reaches every run
configuration which uses it, but one which has its own value of that setting (see
[Settings of its own](#settings-of-its-own)).

### Debug adapter

`Debug adapter` lists the debug adapters of the [DAP settings](#dap-settings), the user-defined ones and those which
plugins bring. Choosing one makes the run configuration use its first debug configuration of the debug mode, or
LSP4IJ's default one when it has none for that mode, and take whether an attach starts it (see [Attach](#attach)).
Choosing the one which the run configuration uses again, before you apply it, restores its debug mode, its debug
configuration and whether an attach starts it, and its own DAP parameters, which a change of the debug mode dropped
meanwhile, and after `Move them to a debug adapter of the settings` (see [Settings of its own](#settings-of-its-own)),
its values of its own. The run configuration copies nothing else of the debug adapter: it uses the debug adapter as it
is when it runs. It only remembers the name of the debug adapter, which it shows if the debug adapter goes missing,
and the id of the [template](#templates) which the debug adapter was created from, which finds it in another IDE, or
one created again in yours once it was removed (see [Shared run configurations](#shared-run-configurations)).

- `Edit…` opens the chosen debug adapter in the settings. What you change there shows in the run configuration at
  once. It is disabled in the templates for new projects
  (`File | New Projects Setup | Run Configuration Templates for New Projects`), for which the settings have no
  `Debug Adapter Protocol` page. The templates of a project's own run configurations have it.
- `New…` opens the `New Debug Adapter Server` dialog of the settings, to create a debug adapter from a
  [template](#templates), with `Choose template...` or `Import template...`, or from scratch, and the run configuration
  then uses it:

  ![Create a new debug adapter](./images/DAP_run_configuration_new.png)

  Its `Store in` stores the debug adapter in the settings of the IDE, or in the project, which shares it (see
  [Debug adapters of the project](#debug-adapters-of-the-project)).
- `Import…` asks for the folder of a [custom template](#custom-template), and opens the `New Debug Adapter Server`
  dialog filled from it. Once you confirm it, the debug adapter is created, and the run configuration then uses it.

Choosing another debug adapter keeps the run configuration's own DAP parameters (see [DAP parameters](#dap-parameters)),
with which the drop-down of the debug configurations stays disabled, unless the debug mode changes with it (see
[Debug Mode](#debug-mode)), and its own `Address` and `Port` of an attach (see [Attach](#attach)). Its own command,
environment variables, wait, mappings, name, URL and installer (see [Settings of its own](#settings-of-its-own)), which
were meant for the debug adapter it used before, are dropped when you apply the run configuration.

A run configuration created from a file, with `Current File` in the run widget or `Debug` in the editor's context menu,
uses the debug adapter whose [mappings](#mappings-tab) match the file, with its first launch configuration, as when you
choose it in `Debug adapter`, but always in the `Launch` debug mode, even for a debug adapter which has attach
configurations only, unless it has no command either, as the one of the [Godot editor](./user-defined-dap/godot.md): it
is then in the `Attach` debug mode, with its first attach configuration (since LSP4IJ 0.31.3). This is when no saved DAP
run configuration matches the file: when one whose `File` is that file, and whose mappings, or those of its debug
adapter, match it, is saved, `Debug` uses a copy of it, with its debug adapter, its debug configuration and its debug
mode, which can be `Attach`. `Debug` in the editor's context menu also
reuses a saved one without a `File`, which debugs the file of the editor, but not one which stores another file.

A run configuration without a debug adapter doesn't run: its check says `No debug adapter is chosen`. Neither does one
whose debug adapter isn't in the settings any more, as one which was removed, or one which a plugin that isn't installed
brings, unless another debug adapter stands in for it (see [Shared run configurations](#shared-run-configurations)):
`Debug adapter` shows it as `Missing: <name> (<id>)`, with the last name which the run configuration knew it
by, or as `Missing: <id>` without one, and the check says, with the same name and id, that it is not in the settings.
Choose another debug adapter. A run configuration without a debug adapter which attaches without starting one (see
[Attach](#attach)) runs all the same, as one of an earlier LSP4IJ did: it connects to a DAP server which runs, at its
`Address` and `Port`, which its check checks. Only a run configuration which has a command of its own (see
[Settings of its own](#settings-of-its-own)) runs without its debug adapter, with its own values: when its debug adapter
is missing, its check says so as a warning, and as an error when the run configuration refers to a debug configuration
of that debug adapter and has no DAP parameters of its own, as it then has none to send.

`Command` shows, read only, the command which the run starts the debug adapter with, in the `Launch` debug mode and
for an attach which starts the debug adapter (see [Attach](#attach)): the run configuration's own command (see
[Settings of its own](#settings-of-its-own)), else the current one of its debug adapter, as it is written, with its
[IntelliJ macros](#intellij-macro-expansion) expanded below it. When the debug adapter has no command, it says so,
with `Enter its command…`, which opens the debug adapter in the settings, as `Edit…` does.

A run configuration whose user-defined debug adapter has no command, and no installer which sets one, shows a warning
for a launch, or for an attach which starts the debug adapter: `Debug adapter '<name>' has no command to start it`.
Enter its command in the [Server tab](#server-tab) of its settings, which `Edit…` opens. A run which has no command to
start the debug adapter with fails with the same message.

### Shared run configurations

A run configuration stored in a shared file (`Store as project file`, in `.run` or `.idea/runConfigurations`) refers to
its debug adapter by its id, as any run configuration. A user-defined debug adapter has an id of its own in each IDE,
also one created from the same [template](#templates), so the run configuration stores too the id of the template which
its debug adapter was created from (`serverTemplateId`) and the name of the debug adapter (`lastKnownServerName`), and
where no debug adapter of the settings has its id, in another IDE, or in yours once you removed its debug adapter, it
uses:

1. the debug adapter which you chose for it in that IDE, see below;
2. else the only user-defined debug adapter created from its template;
3. else, if its debug adapter wasn't created from a template, or no debug adapter of the settings was, the only
   user-defined debug adapter of its name. A run configuration of an earlier LSP4IJ, which stored the name of its debug
   adapter as its own, is found by that name.

`Debug adapter` then shows that debug adapter, and the shared file keeps the id which it stores: it isn't written with
the id of the debug adapter of your IDE, which each member of the team would then change again with their commits. The
id of a debug adapter which a plugin brings is the same in each IDE: a user-defined debug adapter never stands in for
it. Any run configuration, also one which isn't shared, finds its debug adapter in the same way: once you remove its
user-defined debug adapter, one which you create again from the same template, or with the same name, stands in for it.

When several debug adapters of the settings match, the run configuration uses none of them. `Debug adapter` shows
`Several match: <name> (<id>)`, and the check of the run configuration names them:
`Debug adapter '<name> (<id>)' is not in Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol, and
several debug adapters there match it: "<name>" and "<name> (2)". Choose the one which this run configuration uses in
this IDE`. Its `Fix` lists them, and so does `Debug adapter`: the one which you choose is kept at once in
`.idea/workspace.xml`, which IntelliJ keeps out of version control, for every run configuration of the project which
stores the same id, and the shared file stays as it is. Debug adapters of the same name are listed with their ids. A
run configuration which has a command of its own (see [Settings of its own](#settings-of-its-own)) runs with it until
you choose one, and its check says so as a warning. Choosing a debug adapter which doesn't match makes the run
configuration refer to it, in the shared file too, as in the IDE which stored it.

### Settings of its own

A run configuration can have its own values of settings of its debug adapter, which it uses instead of the debug
adapter's: its own command, environment variables, wait, mappings, name, URL or installer. Its own mappings add to
those of a debug adapter which a plugin brings, as before LSP4IJ 0.31.0, rather than replace them. A plugin can set
some for its own run configurations, and a run configuration of an LSP4IJ before 0.31.0 copied them all, see
[Run configurations of an earlier LSP4IJ](#run-configurations-of-an-earlier-lsp4ij). The run configuration then says
which, as `This run configuration has its own command and mappings, instead of the debug adapter's: a change in the
settings of the debug adapter doesn't reach it.` An own URL or installer, which a run doesn't use, is named in a
sentence of its own, as `It also keeps its own URL, which a run doesn't use.` `Use the debug adapter's settings` removes
them when you apply the run configuration, and so does choosing another debug adapter (see
[Debug adapter](#debug-adapter)):

![Settings of its own](./images/DAP_run_configuration_own_values.png)

A run configuration without a debug adapter which has a command of its own runs with it, and says so: choose a debug
adapter to use its settings instead.

A run configuration of a debug adapter which a plugin brings, which an LSP4IJ before 0.31.0 saved, can have values of
its own which that LSP4IJ stored, as the name of the debug adapter, which its editor wrote. The
[conversion](#run-configurations-of-an-earlier-lsp4ij) leaves them, since a plugin can set values of its own on purpose,
so the run configuration names them until you click `Use the debug adapter's settings`.

`Move them to a debug adapter of the settings`, which a `Debug Adapter Protocol` run configuration with its own command,
environment variables, wait or mappings, which a run uses, shows when it uses a user-defined debug adapter, or none and
a command of its own, makes it use a debug adapter of the settings with these values, as the
[conversion](#run-configurations-of-an-earlier-lsp4ij) of the run configurations of an earlier LSP4IJ does: its own
debug adapter, which `Debug adapter` shows, also one which stands in for another (see
[Shared run configurations](#shared-run-configurations)), if its values are those of the debug adapter, else an equal
one, and otherwise a new one, which `Debug adapter` shows as `<name> (new: added to the settings once applied)`. The run
configuration uses it, without values of its own, once you apply it, and only then is a new debug adapter added to the
settings, once, so that `Cancel` leaves the settings as they were. Until then, `Edit…` is disabled for it, as the
settings don't have it yet. Choosing another debug adapter drops it, and choosing the one which the run configuration
uses again keeps its values of its own, which the link offers to move again. Run configurations with the same values
which you move before you apply either use one new debug adapter, and a copy which `Copy Configuration` makes meanwhile
uses it too. A name, a URL or an installer of its own alone doesn't show it: `Use the debug adapter's settings` drops
them, as the conversion does. A run configuration of an earlier LSP4IJ, which the conversion left as it is, with a
user-defined debug adapter and without a wait of its own, shows it too, also without other values of its own, and says
that it connects at once, without the wait of its debug adapter.

`Show differences`, which the hint shows for a run configuration of a user-defined debug adapter with values of its
own which a run uses, opens them in the diff viewer of the IDE, which the editor of the run configuration doesn't show
them in: on the left the command, the environment variables, the wait before connecting and the mappings which the run
configuration runs with, its own ones and those of its debug adapter which it has none of, and on the right those of
its debug adapter. They are shown as the conversion compares them, the command with the paths of path macros written
as the macros, the environment variables by name and the mappings in a fixed order, so that only what differs is
highlighted. The right side is what a run uses after `Use the debug adapter's settings`. Above them, the diff viewer
says what `Move them to a debug adapter of the settings` does: keep the debug adapter, which has these values already,
use another debug adapter of the settings which has them, or add a new one:

![Show differences](./images/DAP_run_configuration_own_values_differences.png)

### Run configurations of an earlier LSP4IJ

An LSP4IJ before 0.31.0 copied the debug adapter into a DAP run configuration when it was created: its command,
environment variables, wait, mappings, name, URL and installer, the DAP parameters of its debug configurations, and the
address and the port of an attach. A change of the debug adapter in the settings, as an installer which updated its
command, didn't reach the run configuration.

LSP4IJ 0.31.0 converts each run configuration which has such a copy, once: those of the project and the template of
the DAP run configurations when the project opens, and then each run configuration which is added, as one which is
imported. A run configuration which can't be converted doesn't stop the conversion of the others, and is tried again
the next time the project opens. A run configuration which LSP4IJ 0.31.0 created or converted isn't converted again:
values of its own which you set, also ones which equal those of its debug adapter, stay.

A temporary run configuration isn't converted, neither one which the workspace kept nor one which is added later: a
plugin may create one for a single run, with a command for that run, which a debug adapter of the settings would keep
after the run configuration is gone (since LSP4IJ 0.31.1; 0.31.0 converted those which the workspace kept). It runs
with its own values, as before, and its editor offers to convert it (see [Settings of its own](#settings-of-its-own)).
Once you save it (`Save Configuration`), it is converted the next time the project opens, as the others.

A copy without environment variables gets those of its debug adapter: `Debug` from a file in LSP4IJ 0.30 didn't copy
them, so that a copy most likely has none only because they weren't copied. A copy without a wait, which `Debug` from a
file did copy, ran without one: it has none, rather than the wait of its debug adapter. Its mappings are its own and
those of its debug adapter together, as a run used both. A copy whose only own value is its debug adapter is converted
too. An earlier LSP4IJ stored a launch and an attach configuration, and DAP parameters of each: a converted run
configuration keeps those of its debug mode, which a run sent, and only these are compared (see
[Debug Mode](#debug-mode)).

- A copy whose command, environment variables, wait and mappings equal those of its user-defined debug adapter is
  dropped: the run configuration uses the debug adapter of the settings, whose changes now reach it. A name, a URL or an
  installer of its own alone is dropped too: how a run debugs didn't depend on them, and the name only labelled its
  messages.
- A copy which differs, as one whose debug adapter an installer updated since, makes the run configuration use a debug
  adapter of the settings with its values: an equal one, which has the same installer, or else a copy of its debug
  adapter, named
  `<debug adapter> (<run configuration>)`, with the command, environment variables, wait and mappings of the run
  configuration, and the URL, debug configurations, attach, installer and [template](#templates) of its debug adapter.
  Run configurations with the same copy use the same debug adapter.
- A copy whose command differs from the one of its debug adapter, whose installer checks or installs it with
  `${server.command}`, as the installers of the GDB and Go - Delve templates check it, keeps its command as its own: the
  installer checked the command of the debug adapter before each run, which then started the command of the run
  configuration, and still does. Its other values are converted as above, and a copy of its debug adapter has the
  command of its debug adapter.
- A run configuration without a debug adapter, or whose user-defined debug adapter was removed, which runs with a
  command of its own, uses a debug adapter of the settings with its values: an equal one, or else one made from its
  values, named after its own name of the debug adapter, or else after the run configuration, with its DAP parameters
  of its debug mode as its debug configuration. An equal one has no installer, and the one made from its values gets
  none: a run without a debug adapter never ran the installer of its copy, which the run configuration keeps, unused.
  `Debug` from a file doesn't choose the one made from its values (see below).
  If that installer has the id of a template of LSP4IJ, or the one which its installer had before LSP4IJ 0.30.3, the
  debug adapter made from its values remembers that [template](#templates). This is so also when a debug adapter
  created since from the same template, or with the same name, stands in for the removed one as the run configuration
  runs (see [Shared run configurations](#shared-run-configurations)): the conversion takes the debug adapter of the id
  of the run configuration only, and uses that other one only if it is an equal one.
- The debug adapter which a run configuration then uses gets the exception breakpoints which you chose in its debug
  sessions, unless it has some already.
- Its own DAP parameters, address and port of an attach which equal those of the debug adapter which it then uses are
  dropped too: the address and the port as they are written, and the DAP parameters with the same variables, such as
  `${file}`, where they are written as such. Those which differ stay its own (see [DAP parameters](#dap-parameters) and
  [Attach](#attach)). A copy without an `Address`, which connected to `localhost`, gets `localhost` as its own when
  the debug adapter which it then uses has another one, so that it keeps connecting there.

One notification, `DAP run configurations now use the debug adapters of the settings`, lists the debug adapters which
were created, with the run configurations which use them, the run configurations which now use another debug adapter of
the settings, which has the same settings as their copy, and the run configurations which couldn't be converted, which
keep their copy: the log of the IDE says why, and the notification is then a warning. `Open Settings` opens the
settings. There is no notification when every converted run configuration kept its debug adapter.

`Debug` from a file, for a file without a saved run configuration, chooses a debug adapter which the conversion
created as a copy of a debug adapter, with the command of a run configuration of one project, only when no other debug
adapter matches the file, also after a restart and once you edit it in the settings. It never chooses one which the
conversion made from the values of a run configuration without a debug adapter: its command may be one for that run
only, as a plugin sets it, and no debug adapter debugged the files of its mappings before (since LSP4IJ 0.31.1). One
which LSP4IJ 0.31.0 created is taken for such a one when it has no installer, which the conversion never gave it. A run
configuration which uses either still does. One which `Move them to a debug adapter of the settings` creates is chosen
as any other.

These run configurations are left as they are, with their [settings of their own](#settings-of-its-own):

- one stored in a shared file (`Store as project file`, in `.run` or `.idea/runConfigurations`): the id of a
  user-defined debug adapter is yours, and the others who use the file don't have it, though their IDEs may find one
  by its template or its name (see [Shared run configurations](#shared-run-configurations)). Its editor says so, and
  `Move them to a debug adapter of the settings` converts it (see [Settings of its own](#settings-of-its-own)): once you
  apply the run configuration, the file refers to a debug adapter of your settings. Until then, it runs as before,
  without a wait when it has none of its own, and with the environment variables of its debug adapter when it has none,
  and it keeps the debug configurations of both debug modes while you don't change its debug mode or its debug adapter,
  or click `Use the debug adapter's settings`: once you apply it after any of these, it keeps the debug configuration
  and the own DAP parameters of its debug mode only;
- one whose debug adapter a plugin brings: a plugin sets its own values on purpose. Values which an earlier LSP4IJ
  stored in it, as the name of the debug adapter, stay too (see [Settings of its own](#settings-of-its-own)), and its
  own mappings still add to those of the debug adapter;
- one which refers to a debug adapter of a plugin which isn't installed: with the plugin, it comes back with its values.
  But a debug adapter whose id looks like a UUID, as the id of a user-defined one does, is taken for a user-defined one
  which was removed: a run configuration of it which has a command of its own gets a debug adapter made from its values
  (see above), also if that id was a plugin's, and installing or enabling the plugin again then doesn't make the run
  configuration refer to the plugin's debug adapter again. Choose it again in `Debug adapter`.

The conversion is one-way. Every DAP run configuration which LSP4IJ 0.31.0 created or converted refers to its debug
adapter, without a copy of it, which an LSP4IJ 0.30.x can't use in full: it still starts the command of the debug
adapter, which it takes when the run configuration has none, but it sends empty DAP parameters, and it has none of the
environment variables of the debug adapter, its wait (it connects at once), its mappings, or its `Address` and `Port`
of an attach.

### Working directory and file

`Working directory` and `File` are options of `Modify options` (see [DAP Configuration Type](#dap-configuration-type)),
which a run configuration created from a file shows with its file. The working directory is the one of the debug adapter's process. Without one, the debug adapter runs in the directory of
the `File`, or in the `File` itself when it is a folder, such as a Go package, and without a file in the project's
directory. The empty `Working directory` field shows this as `File's directory` or `Project directory`. A configuration
created from a file has no working directory, so its debug adapter runs in the directory of that file. For a file whose
directory isn't on disk, as in an archive, it runs in the project's directory, and in a project whose directory isn't on
disk, in the IDE's working directory.

In the `Working directory` and the `File`, a leading `~` is your home directory, as in `~/docs/ruby-test`, and an
absolute path is used as it is. In the `Working directory`, [IntelliJ macros](#intellij-macro-expansion) such as
`$PROJECT_DIR$` are expanded as well, as in the `Command`. A relative `Working directory`, such as `.` or `src`, is
relative to the project's directory. A relative `File` is relative to the `Working directory`, in which the debug
adapter runs, and without one to
the project's directory. `${file}` and `${workspaceFolder}` get the paths that this gives. The browse buttons of both
fields open IntelliJ's file chooser at the path in the field, or, when the field is empty, at the directory that a
relative path in it is relative to. While you type, both fields suggest the files and folders, or only the folders for
the `Working directory`, of the path you are typing, a relative path from that same directory. A `Working directory`
that isn't an existing directory is shown as a warning in the run configuration: the run still starts, and the debug
adapter then runs in the IDE's working directory. A `File` that doesn't exist is shown as a warning too, as the debug
adapter can't run it.

A plugin can set up the environment of a process for its working directory (the `commandLineEnvCustomizer` extension
point), as the [mise](https://mise.jdx.dev/) plugin does from a `mise.toml`, or a
[direnv](https://direnv.net/) plugin from an `.envrc`. The debug adapter's process gets that environment when it starts,
and LSP4IJ looks up the debug adapter's command in its `PATH`, so that the tools which the directory selects, such as its
version of `node`, are the ones that run.

> [!NOTE]
> - **The working directory selects the environment**: without a working directory, that is the environment of the file's directory, so a subdirectory with its own `mise.toml` or `.envrc` applies to the files in it. Set a working directory for the environment of another directory. A configuration created from a file by an earlier version of LSP4IJ stored the project's directory as its working directory, and keeps it: clear the field to run in the file's directory.
> - **The debug adapter runs with them too**: its own command, such as `node`, is the directory's. A project pinned to a version that the debug adapter doesn't support can keep it from starting.
> - **Precedence**: the directory's environment is applied when the process starts, after the environment variables of the debug adapter, so it wins over a variable that both set.
> - **Windows**: with a working directory, a debug adapter's command without its extension, such as `node` or `npx`, is looked up with the extensions in `PATHEXT`, as Windows does, so that the directory's `node.exe` or `npx.cmd` starts.
> - **Tools not bundled**: LSP4IJ doesn't bundle mise or direnv. Install the tool and its IntelliJ plugin. The mise plugin customizes the processes of other plugins only with its `useMiseInAllCommandLines` setting, which is off by default.

#### Debug Mode

`Debug Mode` chooses the request that starts the debug session: `Launch`, for the debug adapter to start the program,
or `Attach`, for it to attach to a program which runs already. Both are one form, as the `Transport` of a language
server: under `Attach` are what only an attach has, its `Address`, its `Port` on the line below, and below them
`Start the debug adapter, and send it the attach request` (see [Attach](#attach)). They are disabled for `Launch`,
rather than hidden, so that they don't move when you switch: only the comment under the check box, which says what an
attach does, shows for `Attach` only. Below them, `Debug configuration:` and `DAP parameters (JSON)` are those of the
selected debug mode.

A run configuration stores one debug configuration, of its debug mode, and its own DAP parameters once, as a language
server stores one command. Switching the debug mode uses the first debug configuration of the new debug mode, as a new
run configuration does, without the run configuration's own DAP parameters (see [DAP parameters](#dap-parameters)),
which were meant for the other debug mode: a launch and an attach take different ones. Switching back before you apply
the run configuration brings back the debug configuration and the own DAP parameters which you had in that debug mode,
so that switching doesn't lose what you edited. Once you apply it, it stores those of its debug mode only.

Choosing a debug adapter which has [predefined configurations](#predefined-configurations) for one debug mode only
selects that mode, as switching does: `Attach` for one with attach configurations only, `Launch` for one with launch
configurations only. With both, or none, the debug mode stays as it is.

A run configuration of an earlier LSP4IJ stored a launch and an attach configuration, and DAP parameters of each: it
keeps those of its debug mode, which a run sends, as it did, and drops the others once you change its debug mode or
its debug adapter, or once it is [converted](#run-configurations-of-an-earlier-lsp4ij). Saved without such a change,
as one in a shared file which others use with an earlier LSP4IJ, it is stored as it was.

#### Launch

In the `Launch` debug mode, the client starts the `Command` of the [Server tab](#server-tab) of the debug adapter,
connects to the debug adapter as its `Transport` says: over its standard input and output, or over a socket, on the
port of its `${port}` (see [LSP4IJ placeholders](#lsp4ij-placeholders)), on a fixed port, or at the address and the
port that its `Log pattern before proceeding` finds, as for Go Delve, and sends the JSON of `DAP parameters (JSON)` as
a `launch` request. That JSON is
what the debug adapter documents as its launch configuration, as the `launch.json` of
VS Code has it: LSP4IJ replaces its [IntelliJ macros](#intellij-macro-expansion) and its
[LSP4IJ placeholders](#lsp4ij-placeholders), such as `${file}`, and sends the rest as it is.

#### Predefined configurations

`Debug configuration:` lists the predefined debug configurations of the debug adapter for the selected debug mode, its
launch configurations for `Launch`, and its attach configurations for `Attach`. The run configuration uses the one
which you choose, and shows its DAP parameters below it once you add `DAP parameters` with `Modify options` (see
[DAP parameters](#dap-parameters)), unless it has DAP parameters of its own, as its tooltip says.

They come from the [template](#templates) of the debug adapter: the files next to its `template.json` whose names start
with `launch.` or `attach.`, such as `launch.json` or `attach.tcp.json`
(see [Template descriptor](#template-descriptor)).
A debug adapter which has none for a debug mode, as a user-defined one created without a template, shows a hint for that
mode instead of an empty drop-down, and the run configuration uses LSP4IJ's default configuration of that mode,
`Launch file` or `Attach file`. So does a run configuration without a debug adapter, or whose debug adapter isn't
found, whose hint says so. Then:

- **Enter the DAP parameters**: add `DAP parameters` with `Modify options`, click `Edit DAP parameters` and edit them
  (see [DAP parameters](#dap-parameters)): the run configuration keeps them, and a copy of the run configuration
  (`Copy Configuration` in `Run > Edit Configurations...`) starts with them.
- **Create the debug adapter from a template**, with `Choose template...` in the `New Debug Adapter Server` dialog, when
  LSP4IJ has one for it: it comes with the template's predefined configurations.
- **Contribute a template** for a debug adapter that LSP4IJ has none for: a folder in
  [`templates/dap`](https://github.com/redhat-developer/lsp4ij/tree/main/src/main/resources/templates/dap), whose
  `launch.*` and `attach.*` files are then offered here.

A run configuration whose debug configuration isn't in its debug adapter any more, and which has no DAP parameters of
its own, doesn't run: its check says, as `Launch configuration '<id>' is not in the debug adapter`, to choose another
one, or to give the run configuration its own DAP parameters with `Edit DAP parameters`, which the `DAP parameters`
option of `Modify options` shows.

#### DAP parameters

`DAP parameters` in `Modify options` shows them, and a run configuration with DAP parameters of its own shows them
always. `DAP parameters (JSON)` shows, read only, the DAP parameters of the debug configuration which the run configuration
uses, with `${file}` and `${workspaceFolder}` filled in from the `File` and the `Working directory`, as the run fills
them (see [LSP4IJ placeholders](#lsp4ij-placeholders)). Without a `File`, `${file}` stays as it is: the run takes the
file of the selected editor. The field is as high as its JSON, up to 15 lines: longer DAP parameters scroll in the
field, which follows the caret.

`Edit DAP parameters` gives the run configuration its own copy of these DAP parameters, as the debug configuration has
them, with `${file}` and `${workspaceFolder}`, to edit, as to add an argument of the program or the `port` of an
attach. The run configuration then sends its own copy, and `Debug configuration:` is disabled.
Below the copy, the editor says which debug configuration the run configuration refers to, with its debug adapter, as
`Own copy: debug configuration 'Launch JavaScript file' of 'VSCode JS Debug' is not used.`, and so do the two links
below it. `Reset to 'Launch JavaScript file' of 'VSCode JS Debug'` removes the copy: the run configuration uses the debug
configuration again. That is the debug configuration which the copy was made from, unless you chose another debug
adapter since, which keeps the copy: the texts, the comparison and the reset then use the debug configuration which the
run configuration refers to in that debug adapter. The copy belongs to the debug mode: the run configuration stores the
one of its debug mode only (see [Debug Mode](#debug-mode)).

`Compare with 'Launch JavaScript file' of 'VSCode JS Debug'`, above it, shows the copy as the editor has it, edits not
applied yet included, against the DAP parameters of the debug configuration which the run configuration refers to, read only on the
left, in the diff viewer of the IDE. A change which you take over changes the copy in the editor, which `Apply` saves. The link is
disabled, with a tooltip which says why, without a debug adapter, or when the debug adapter no longer has that debug
configuration.

![Own DAP parameters](./images/DAP_run_configuration_own_parameters.png)

#### Attach

In the `Attach` debug mode, the client sends the JSON of `DAP parameters (JSON)` as an `attach` request. By default, it
starts no process: it connects to a DAP server which already runs, at the `Address` and the `Port` under `Attach`, as
one that `dlv dap --listen` starts, or the debuggee of debugpy. Both are disabled for `Launch`.

A DAP server which runs already can also start the program itself, as the one of the
[Godot editor](./user-defined-dap/godot.md) starts a scene. For it, set `"request": "launch"` in the
`DAP parameters (JSON)`: the client then connects as an attach does, sends them as a `launch` request, and `Stop` ends
the program, as for a launch (since LSP4IJ 0.31.3). With `Start the debug adapter, and send it the attach request`, it
always sends an `attach` request.

The references of the debug adapter's own `Address` and `Port` are used for `Launch` too, when the debug adapter asks
LSP4IJ to attach to another process which the program starts, as debugpy does for each Python process: they say where
the configuration of that session has its address (since LSP4IJ 0.31.3).

The `Address` and the `Port` take the address or the port itself, as `localhost` or `5678`, or a reference to a value of
the `DAP parameters (JSON)` of the attach: `$` and its key, with `.` for a value of a nested object, as `$port` or
`$connect.host`, or the same in braces, as `${port}` or `${connect.host}`. A reference keeps the field and the JSON the
same, as for debugpy, whose `connect.host` and `connect.port` are the address of the debug adapter itself. The value of
a reference is shown next to its field, for an attach, and `?` when the JSON has no such value. The tooltip of each
field says this too, and the hint under the `Port` says what it is, `The port that the running debug adapter listens
on.`, as the one of a language server which attaches to a running language server.

An empty `Address` or `Port` takes the one of the debug adapter, which the [Configuration tab](#configuration-tab) of
its settings has, as its template gives it, as `$connect.host` and `$connect.port` for Python - Debugpy: the empty
field shows it in grey, and the value of a reference next to it. A value which you type is the run configuration's own.
A run configuration of an earlier LSP4IJ which isn't converted yet (see
[Run configurations of an earlier LSP4IJ](#run-configurations-of-an-earlier-lsp4ij)) connects without an `Address` to
`localhost`, as it did, and not to the address of its debug adapter: its empty `Address` shows `localhost`.

Some debug adapters attach to the program themselves, and talk DAP only over their standard input and output, as GDB,
edb, netcoredbg and perl-dap do. For these, check `Start the debug adapter, and send it the attach request` under
`Attach`: the
attach then starts the `Command` of the `Server` tab of the debug adapter, connects to it as a launch does, and sends it
the attach request, with what the debug adapter attaches to, such as a process id or a node. The `Address` and the
`Port` don't apply then. Stopping the session ends the debug adapter's process. For an adapter process started by
LSP4IJ, Stop, or Cancel while the session still starts, first waits up to five seconds for its DAP `terminate` or
`disconnect` request to finish, so that the adapter can clean up a start which it has to interrupt. A refused or
unanswered end request is reported as an error, once the adapter answered `initialize`; an adapter which closes its
connection instead ends the session normally. An adapter which talks DAP over a socket, as with `${port}`, is then
ended at once, as it doesn't read its standard input. An adapter which talks DAP over its standard input and output
gets EOF on its input, and has up to ten seconds to exit. If it still does not exit, the console explicitly reports
that its process tree is being forcibly terminated. This happens at the latest 16 seconds after Stop, also when the
adapter no longer reads its input. A program which was already running when the adapter started, and which the adapter
attached to, isn't terminated with it, also when macOS shows it below the adapter's debugger. The UI remains
responsive during these waits; repeated Stop requests share the same shutdown. When the IDE exits, or the tab of the
session is closed, while the session runs, both `Terminate` and `Disconnect` of the dialog end it in this way, and the
IDE waits for it. An attach to an already running DAP server closes only that connection, without owning or killing the
server process.
LSP4IJ disconnects without asking the adapter to terminate the program it attached to. The templates of these debug adapters check it, with
`"attach": {"startServer": true}` (see [Template descriptor](#template-descriptor)), and a run configuration takes it
from its debug adapter when you choose the debug adapter: it is the run configuration's own setting then, which you can
change.

### IntelliJ macro expansion

You can use [built-in IntelliJ macros](https://www.jetbrains.com/help/idea/built-in-macros.html) in DAP configuration parameters. This allows you to reference project and file paths without hardcoding absolute paths.

For example, you can use `$PROJECT_DIR$` to reference the root of the project:

```json
{
  "program": "$PROJECT_DIR$/src/main.js"
}
```

You can also use `$FilePath$` to reference the path of the currently selected editor file:

```json
{
  "program": "$FilePath$"
}
```

Here are some useful standard built-in macros that you can use:

- `$WORKSPACE_DIR$`: The path to the workspace where the current project belongs. The workspace is the root of the open file hierarchy and can include multiple projects.
- `$PROJECT_DIR$`: The root of the project.
- `$USER_HOME$`: The user's home directory.
- `$FilePath$`: The path of the currently selected editor file.

Macro expansion is applied to string values in DAP parameters, including values nested inside objects and arrays, and
to the `Command` and the `Working directory`.

### LSP4IJ placeholders

Next to the IntelliJ macros, LSP4IJ replaces placeholders of its own:

- `${port}`, in the `Command` of the [Server tab](#server-tab) of the debug adapter whose `Transport` is a socket: a
  free port, which LSP4IJ chooses as it starts the DAP server, or the `Fixed` port. The client then connects to the
  server on that port, on `127.0.0.1` or `::1`, so a DAP server which listens on `localhost` is reached either way.
  Over the standard input and output, `${port}` stays as it is.
- `${address}` and `${port}`, in the `Log pattern before proceeding` of the `Server` tab, as in
  `DAP server listening at: ${address}:${port}`: the client connects to the address and the port that the DAP server
  writes in their place (see the [Go Delve example](./user-defined-dap/go-delve.md)), when the `Transport` is a socket,
  on an `Auto` port, and the command doesn't take `${port}`. Each matches where the pattern
  has it, right after the text before it, and not further on in the line. `${address}` takes a host name, an IPv4
  address, or an IPv6 address in brackets, as `[::1]` in what rdbg writes,
  `DEBUGGER: Debugger can attach via TCP/IP ([::1]:12345)`: the client connects to it without its brackets. For an
  address which stands for all the addresses of the machine, as `0.0.0.0` or `[::]`, which isn't one to connect to,
  the client connects to the loopback addresses, as without `${address}`.
- `${file}`, in the [DAP parameters](#dap-parameters), and in the `Command` of the `Server` tab, for a debug adapter
  which takes the program to debug on its command line, as `rdbg` of the
  [Ruby rdbg example](./user-defined-dap/ruby-rdbg.md): the `File` of the run configuration, the one to run or
  debug. Without a `File`, as in VS Code, the file of the selected editor when the run starts, if that file is on
  disk: a file that only the IDE has, as one inside an archive, doesn't count. With neither, the run fails before the
  debug adapter starts, instead of sending or running `${file}` as it is: select an editor of the file, saved on disk,
  or set the `File`. A restart of the program in its debug session and a rerun use the file of the run, not the file
  of the editor which is selected then, as the one where the program stopped. In the `Command`, write it in double
  quotes, as `"${file}"`, so that a path with a space stays one argument; an attach which doesn't start the debug
  adapter doesn't need it. LSP4IJ replaces it in the `Command` since 0.31.0, so a template whose command takes it
  says `"minLsp4ijVersion": "0.31.0"` (see [A minimum version of LSP4IJ](../Installer.md#a-minimum-version-of-lsp4ij)).
- `${workspaceFolder}`, in the DAP parameters: the `Working directory` of the run configuration, and without one the
  project's directory. For a configuration created from a file, that is the project's directory, not the folder of the
  file, in which its debug adapter runs.

For example:

```json
{
  "program": "${file}",
  "cwd": "${workspaceFolder}"
}
```

## DAP settings

The debug adapters are created, edited and removed in the
`Build, Execution, Deployment | Debugger | Debug Adapter Protocol` settings page: `+` opens the
`New Debug Adapter Server` dialog, as `New…` of a run configuration does, `-` removes the selected user-defined
debug adapters once you confirm it, and `Import...` creates one from a [custom template](#custom-template), as
`Import…` of a run configuration does. `Export selected Debug Adapter Server(s)` and `Export All` write the selected,
or all, user-defined debug adapters to a zip (see [Exporting debug adapters](#exporting-debug-adapters)). The page of a
debug adapter which a plugin brings shows its description, and its mappings read only.

![DAP settings](./images/DAP_settings.png)

What you change in the `Name` of a debug adapter, in its `Server`, `Mappings` and `Installer` tabs, and in the `Address`
and the `Port` of its `Configuration` tab reaches every run configuration which uses the debug adapter, except the
settings which a run configuration has of its own (see [Settings of its own](#settings-of-its-own)). These don't:

- the `Trace` of the `Server` tab, and the `Working directory`, `File`, `Debug Mode` and DAP parameters of the
  `Configuration` tab, which aren't kept (see [Server tab](#server-tab) and [Configuration tab](#configuration-tab));
- `Start the debug adapter, and send it the attach request`, which a run configuration takes only when you choose the
  debug adapter in it, as its own setting (see [Attach](#attach)), until debug adapters get a transport of their own
  ([#2563](https://github.com/redhat-developer/lsp4ij/issues/2563)).

### Debug adapters of the project

A project can share debug adapters with everybody who uses it: each one is a folder of `.lsp4ij/dap` in the project,
with its `template.json` and the files of its debug configurations, which you commit with the project. In this project,
a debug adapter of the project replaces the debug adapter of the IDE with the same id.

`Store in` of the `New Debug Adapter Server` dialog chooses where a new debug adapter goes: `This IDE`, the default,
stores it in the settings of the IDE, for all your projects, and `This project` stores it in `.lsp4ij/dap`. LSP4IJ
starts the debug adapters of a project only once the project is trusted, as they run programs: `This project` is
unavailable in a project which isn't trusted. The project doesn't share environment variables: those of the dialog stay
on this machine, in the workspace file of the project.

![Store in This project](./images/DAP_new_store_in_project.png)

Once the project has debug adapters, or a `.lsp4ij/dap` folder, the `Debug Adapter Protocol` page lists them in the
`This project (.lsp4ij/dap)` group, and those of the IDE and of the plugins in the `This IDE` group. A debug adapter of
the IDE which one of the project replaces says `replaced in this project`.

![Debug adapters of the project](./images/DAP_settings_project.png)

The page of a debug adapter of the project says where it is stored, with a link which opens its `template.json`.
`Apply` writes its folder, and the run configurations which use the debug adapter keep their debug configurations,
whose ids are the names of their files. A command which an installer set, which the folder can't take, as one which
needs another transport than the folder's, stays on this machine, and the page says so. A change of the folder which
the page has loaded, as the command which an installer writes, shows in the page where you didn't change it, and
`Apply` keeps it; where you did, `Apply` tells you that the folder changed, and the next `Apply` writes your change over
it. A pull, or another tool, which changes the folder while the settings show loads only once you close them: until
then, the page doesn't show the change, and `Apply` tells you that the folder changed. To keep the change, close the
settings and open them again, which shows it, before you make your edits; `Apply` again writes all the values of the
page over the change.

The editor completes the keys of a `template.json` in `.lsp4ij/dap`, shows what each is, and marks a wrong value, with the
[JSON Schema](../../src/main/resources/jsonSchema/debugAdapterTemplate.schema.json) of its [fields](#template-descriptor).
A key which LSP4IJ doesn't know has a weak warning, such as `Unknown key 'lanch': this version of LSP4IJ ignores it`: it
is misspelt, or for a later version. Since LSP4IJ 0.31.3.

![Completion in the template.json of a debug adapter](./images/DAP_template_completion.png)

The context menu of the list moves and copies debug adapters, which keep their id, so that the run configurations
still find them, and their debug configurations, which the run configurations of the project select:

 * `Copy to Project` stores a copy of a debug adapter of the IDE in the project: the other projects keep the one of
   the IDE.
 * `Move to Project` stores it in the project, and removes it from the IDE: the other projects no longer have it.
 * `Move to IDE` stores a debug adapter of the project in the settings of the IDE, and removes its folder from the
   project. When it replaces the debug adapter of the IDE that you copied or moved to the project in this session of
   the IDE, the debug configurations take back the ids of the IDE, which the run configurations of the other projects
   select. After a restart of the IDE, they keep the ids of the project.

In IntelliJ 2026.2 and later, the tooltip of each action says what it does, or why it is disabled (since LSP4IJ
0.31.2).

The environment variables go along on this machine, as the folder doesn't have them.

When the command starts with a path of this machine, outside of your home and of the project, and the `PATH` finds the
same program by its name, LSP4IJ asks whether the project shares [the name or the
path](../UserDefinedLanguageServer.md#the-path-of-the-program) (since LSP4IJ 0.31.3).

`-` of a debug adapter of the project deletes its folder, which the local history keeps, for everybody who uses the
project once the change is committed.

When the project isn't trusted, the page says how many debug adapters of the project wait for its trust, with a link
which trusts it. They load as soon as you trust the project there, or in the banner of the IDE. Once
`Trusted Locations` in the settings of the IDE have the project, that link loads them without a question.

Once the project is trusted, LSP4IJ asks nothing more: the debug adapters which a pull brings, or the new command of
one, run as the folder has them, as a trusted project runs the build scripts which a pull brings with Gradle or Maven.
Review the changes of `.lsp4ij` in a pull as you review those of the build.

What the project shares is what the folders of `.lsp4ij/dap` have: the name, the URL of its page, the command, the
transport, how LSP4IJ waits for the debug adapter to be ready, the mappings, the debug configurations, one file each,
the attach settings, the installer, the template which the debug adapter was created from, and its base, in the `base/`
folder of its folder, against which a [template update](#template-updates) merges. A command which an installer set and
which the folder can't take, and the environment variables, stay on each machine. The `Server` tab of a debug adapter of
the project edits its environment variables, which LSP4IJ keeps in the workspace file of the project,
`.idea/workspace.xml`, which isn't committed. So they come back when the project opens again, and when a checkout
brings back a folder that another branch didn't have. `-` forgets them. A pull which adds, changes or removes a folder of
`.lsp4ij/dap` loads once the IDE sees the change, and the run configurations which use a debug adapter follow its debug
configurations.

### Compare with template

A user-defined debug adapter created from a [template](#templates) copies the values of the template once: a later
LSP4IJ can improve the template, and the debug adapter keeps its copy. `Compare with template`, above the tabs of its
page, shows its values against those which the template has in this LSP4IJ, in the diff viewer of the IDE, for each of
these parts which differs, one after the other, in the order of the tabs:

- the mappings,
- each debug configuration, by the name of its file in the template, as `launch.json`,
- the installer.

The template is on the left, read only, and the page on the right. Take over what you want into the installer with the
arrows of the diff viewer, or edit it there, and the `Installer` tab has it, which `Apply` saves, as any change of the
page, and `Cancel` drops. Nothing changes otherwise. The mappings and the debug configurations are shown read only: the
`Mappings` tab changes the mappings, and the `Configuration` tab doesn't keep changes of the debug configurations. The
command and the environment variables, which have your own paths, aren't compared. A debug adapter which has the values
of its template says so in a message.

It works for debug adapters created by an earlier LSP4IJ too, once they know their template (see
[Templates](#templates)). The link is disabled, with a tooltip which says why, for a debug adapter whose template this
LSP4IJ doesn't have, and the page of a debug adapter created without a template doesn't have it.

### Template updates

When the IDE starts, once the first project is open, LSP4IJ tells which of your debug adapters created from a template
have a template which a later LSP4IJ improved, as it tells it for language servers (see
[Template updates](../UserGuide.md#template-updates)): one notification for each, with `Show changes`, `Apply` and
`Ignore this version`. The values are those which [Compare with template](#compare-with-template) compares:

- the mappings, merged whole,
- each debug configuration, by the name of its file in the template, as `launch.json`, merged key by key: one which the
  template added is added, and one which it removed is removed, unless you changed it,
- the installer, merged key by key.

The command and the environment variables, which have your own paths, aren't updated. As for a language server, a
debug adapter created by LSP4IJ 0.31.0 or earlier is told only of a change in a release after 0.31.0. A debug adapter
created by an LSP4IJ before 0.31.0 doesn't know what its template was: it gets `Show changes` without `Apply`, and the
merge window shows its own value in the middle, and on the right its value with the keys of the template which it
lacks, or the whole installer of the template if its own installer lacks some.

A debug adapter of the project is told of in its project, after each load of `.lsp4ij`: as the project opens, and once a
pull changed the folder, rather than once per start of the IDE. Its notification says where the project shares it, as
the update changes the files there, which everybody who uses the project gets once you commit them: `Apply` and
`Show changes` write the debug configurations, the mappings, the installer and the new base in one change of the
folder, and `Ignore this version` writes the version into the `ignoredTemplateVersion` of its `template.json`, which
the whole team ignores once you commit it. Your teammates aren't told of an update which you committed once their pull
loaded, nor are those who run an earlier LSP4IJ, whose template is older than the base, and a version of a later
template which a teammate ignored stays ignored. If a file of the folder has unsaved changes, or the folder changed
since `Apply` or `Show changes` began, as by a pull, nothing is written, a notification says why, and the notification
of the update stays. See [Template updates of the language servers of the
project](../UserDefinedLanguageServer.md#template-updates-of-the-language-servers-of-the-project) for the rest, which is
the same for debug adapters.

### Server tab

The `Server` tab specifies how the DAP server starts:

![DAP settings/Server](./images/DAP_settings_server.png)

- `Transport`: how the client talks to the DAP server, `Standard input and output (stdio)` or `Socket`, and for a
  socket, its `Port`: `Auto`, a free port which LSP4IJ chooses and which the command takes as `${port}`, or the port
  which the DAP server chooses and writes, which the `Log pattern before proceeding` finds as `${port}`, as for Go
  Delve; or `Fixed`, a port which the DAP server listens on, which the command takes as `${port}`, or which it listens
  on by itself. LSP4IJ starts the DAP server and connects to it: to attach to one which runs already, use the `Attach`
  debug mode (see [Attach](#attach)). A socket on an `Auto` port with a command which doesn't take `${port}` and no log
  pattern which finds it can't be applied, and nor can a `Fixed` port of 0. A command which takes `${port}` with the
  standard input and output gets a warning: `${port}` stays as it is then.
- `Command`: the command which starts the DAP server. It can take `${port}` and `${file}`, see
  [LSP4IJ placeholders](#lsp4ij-placeholders).
- The environment variables of the DAP server's process. A run configuration which needs other environment variables
  uses a debug adapter of its own, with them.
- `Connect to the server by waiting:` `Timeout(ms) before readiness`, the time the client waits before it connects, or
  `Log pattern before proceeding`, a text which the DAP server writes at the start of a line once it is ready, for
  which the client waits as long as the DAP server writes nothing, or goes on writing, and up to 30 seconds after the
  last line which it wrote (see below).

The `Trace` of this tab isn't kept: each run configuration has its own `Trace` (see
[DAP server traces](#dap-server-traces)).

The client connects to the DAP server as its `Transport` says. Over the standard input and output, a `Log pattern
before proceeding` only says that the DAP server is ready: its `${address}` and `${port}` aren't used. To attach, the
client connects to the `Port` under `Attach` of the run configuration, or else of the debug adapter. An attach that
starts the DAP server (see [Attach](#attach)) connects to it as a launch does.

A debug adapter saved by an LSP4IJ before the `Transport` existed gets the one which matches how the client talked to
it: a socket on an `Auto` port if its command takes `${port}`, or if its `Log pattern before proceeding`, which the
client waits for, finds `${port}`, and otherwise the standard input and output. A debug adapter created from a
[template](#templates) without a `socket` gets its transport the same way (see [Custom template](#custom-template)),
and an installer which sets a command which takes `${port}` switches the standard input and output to a socket on an
`Auto` port. A run configuration with a command of its own, as a plugin sets one, or one of an earlier LSP4IJ which
isn't [converted](#run-configurations-of-an-earlier-lsp4ij) yet, is talked to as before: with a socket when the client
knows a port, the one of `${port}` in its command or the one which the log pattern finds, and otherwise over the
standard input and output.

A DAP server whose process exits by itself before it answered the `initialize` request, as vscode-js-debug when its
`node` is a version manager's shim without a version for the directory, is reported as a DAP server which didn't start,
in the console and in a balloon, with its exit code and the last lines of its error output, instead of
`Debug session ended.` So is a DAP server which closes its connection before it answered,
while its process goes on running for more than two seconds, or which LSP4IJ didn't start, as one that an attach
connects to: the session says that it closed its connection before the debug session could start, with the last lines
of its error output, if it has one. A
command which can't be run at all, as one without any `node`, fails the run before the debug session starts, with
`Cannot run program`.

A DAP server which LSP4IJ starts and waits for with a `Log pattern before proceeding`, and which writes lines, none of
which matches it, and then nothing for 30 seconds, as one whose pattern doesn't match what it writes, didn't start
either, instead of leaving the session at `initializing`: the console and a balloon say so, with the pattern and the
last lines which the DAP server wrote on its standard output and error, and LSP4IJ ends its process. A DAP server which
writes nothing at all, as one which installs or compiles what it needs before it starts without a word, as the Julia
template's on its first run, is waited for as long as it takes, and so is one which goes on writing, as with its
progress. The `Timeout(ms) before readiness` doesn't change these 30 seconds: it is the other way of waiting, a time
after which the client connects.

### Mappings tab

The `Mappings` tab specifies the files that this DAP server handles: you can set breakpoints in them, and run or debug them from the editor's context menu. Stepping into a file that isn't mapped still works and shows its stack frame.

![DAP settings/Mappings](./images/DAP_settings_mappings.png)

The mappings also decide which native line breakpoints are forwarded to the DAP server, see
[Forwarding native line breakpoints](#forwarding-native-line-breakpoints).

A file matches when one of the mappings applies to it. There are three kinds of mappings:

- `Language`: an [IntelliJ Language](https://plugins.jetbrains.com/docs/intellij/custom-language-support.html).
- `File type`: an [IntelliJ File type](https://www.jetbrains.com/help/idea/creating-and-registering-file-types.html).
  It only applies when your IDE knows this file type, which depends on the IDE and its plugins.
  A file type your IDE doesn't know is shown as `(Unknown)`.
- `File name patterns`: patterns for the file name, such as `*.go` or `go.mod`. They work in every IDE.

### Configuration tab

The `Configuration` tab has the form of a run configuration (see [Debug Mode](#debug-mode)): `Debug configuration:`
shows the debug configurations of the debug adapter for the selected debug mode, which its [template](#templates)
gives, with the DAP parameters of the one which you choose, and the lines under `Attach` have the attach settings of
the debug adapter: the `Address` and the `Port` which an attach connects to, which a run configuration uses while its
own are empty, and `Start the debug adapter, and send it the attach request`, which a run configuration takes when you
choose the debug adapter (see [Attach](#attach)).

![DAP settings/Configuration](./images/DAP_settings_configuration.png)

Its `Working directory`, `File` and `Debug Mode`, and the DAP parameters which you change there, aren't kept: they
belong to a run configuration, which can have its own DAP parameters with `Edit DAP parameters` (see
[DAP parameters](#dap-parameters)). While the page is open, switching the debug mode and back brings back the debug
configuration and the DAP parameters which you had in that debug mode.

### Installer tab

The `Installer` tab holds the JSON of the [installer](../Installer.md) of
the DAP server, as its [template](#templates) gives it. Before the first debug session of the DAP server in each IDE
session, LSP4IJ runs the `check` of the installer, and its `run` if the check fails, in a console, and then starts the
debug session (see [When the installer runs](../Installer.md#when-the-installer-runs)). An installer which sets the
`Command` sets it in the `Server` tab of the debug adapter, for every run configuration which uses it, and in the run
configuration of the debug session when it has a command of its own. An installer with a `start` checks before each
debug session that the debug adapter can start, with its command (see
[Before each start](../Installer.md#before-each-start)), and the debug session starts the command which it checked, with the environment variables which it checked: a
`Command` or environment variables which you apply in the settings while the check runs are used from the next debug
session on.

![DAP settings/Installer](./images/DAP_settings_installer.png)

The `Installer` tab of a user-defined debug adapter has three links, with a console, to check or run its installer by
hand, without starting a debug session, as the LSP console does for a language server: `Check Installation`,
`Run Installation` and `Check / Run Installation`.

The `Installer` tab of the debug session has the same three links, which run the installer again. Its console shows the
`check` from the start of the session, and the `run` if the check failed, with the directory, the `PATH` and the exit
code of each command. When an installation fails, `Show Installer Tab` in its notification opens this tab. It has the
installer which ran at the start of the session, the current installer of the debug adapter. Without any installer, it
says that the debug adapter has none, without the links. When the JSON of the installer is empty or isn't a JSON
object, the links say so in the console of the tab and in a notification.


## Breakpoints

### Adding breakpoint

When a file can be debugged using a DAP server specified in the [Mappings tab](#mappings-tab), a breakpoint can be added.

![DAP Breakpoint set](./images/DAP_breakpoint_set.png)

### Breakpoints on one location of a line

When the DAP server of a running debug session gives the locations of a line where a breakpoint can be set, with the
[breakpointLocations](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_BreakpointLocations)
request (`supportsBreakpointLocationsRequest`), as vscode-js-debug, lldb-dap, GDB and java-debug do, a line with two or
more locations, such as one with an arrow function or a lambda, offers a breakpoint on the whole line or on one of its
locations, as IntelliJ does for the lambdas of Java:

* clicking the gutter asks which one, and the inline breakpoint icons of the line show where they are;
* a breakpoint on a location is sent with its column, so that the program stops there, and its icon shows at it;
* without a running session that gives the locations, a breakpoint is on the whole line, as before.

### Forwarding native line breakpoints

For a mapped file, LSP4IJ contributes its own `DAP Breakpoint` type. However, when the file's language
already has its own debugger (for example the bundled JavaScript or Python debugger), the IDE may
create that debugger's native line breakpoint in the gutter instead of a `DAP Breakpoint`.

While a DAP session is running, LSP4IJ forwards native line breakpoints in files that match the
[Mappings tab](#mappings-tab) to the DAP server, so they are hit like a `DAP Breakpoint`:

- There is nothing to configure, and you don't need to add a second breakpoint on the same line.
- The breakpoint keeps its native type in the gutter.
- The language's own debugger is not affected outside a DAP session.

When a `DAP Breakpoint` and a native line breakpoint are on the same line, only the `DAP Breakpoint` is
sent to the DAP server. The native breakpoint is shown as ignored for this debug session.

### Verify breakpoint

When the DAP server starts, breakpoints are sent to it, and it responds with the status of those breakpoints — 
whether they are validated or not.

For example, when the DAP server [VSCode JS Debug](./user-defined-dap/vscode-js-debug.md) starts, it invalidates all breakpoints.:

![DAP Breakpoint invalid](./images/DAP_breakpoint_invalid.png)

When the program starts, it checks and validates the breakpoints.

![DAP Breakpoint invalid](./images/DAP_breakpoint_checked.png)

### Conditional breakpoint

Conditional breakpoints are also supported. Here is an example of a conditional breakpoint written in JavaScript:

![DAP Conditional Breakpoint](./images/DAP_conditional_breakpoint.png)

### Hit condition

A breakpoint also has a `Hit condition`, in the `Breakpoints` dialog (`Run | View Breakpoints...`), which the DAP server
reads, such as `3` or `>= 3`, to stop only at some hits of the breakpoint. It is sent to the DAP server with the
breakpoint.

A DAP server which doesn't announce that it supports conditions (`supportsConditionalBreakpoints`) or hit conditions
(`supportsHitConditionalBreakpoints`), as netcoredbg for hit conditions, may ignore them and stop at each hit. The
tooltip of a breakpoint which has one then says so while the session runs, and so does the `Console`, once per
breakpoint (since LSP4IJ 0.31.3). This goes for function and data breakpoints too.

### Logpoint

A breakpoint whose `Suspend` option is unchecked logs instead of stopping. Its `"Breakpoint hit" message` and
`Evaluate and log` expression are sent to the DAP server as a
[logpoint](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_SourceBreakpoint), whose message
the DAP server writes to the console without stopping the program; the expression is evaluated by the DAP server.
A DAP server which doesn't support logpoints stops at it: LSP4IJ then evaluates the expression in the stopped frame,
logs it, and resumes the program. A breakpoint which suspends logs its expression when it stops.

### Function breakpoints

When the DAP server supports
[function breakpoints](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetFunctionBreakpoints)
(`supportsFunctionBreakpoints`), a breakpoint can be set on a function by its name rather than on a line. In the
`Breakpoints` dialog (`Run | View Breakpoints...`), click `+`, choose `DAP Function Breakpoint`, and enter the name of
the function as the DAP server names it, such as `main` or `Point.move`.

A function breakpoint has the `Condition`, `Suspend` and logging options of a line breakpoint, and a `Hit condition`,
which the DAP server reads, such as `3` or `>= 3`; its name and hit condition can be changed in the dialog. The enabled
function breakpoints are sent to the DAP server when the debug session starts, and all of them again whenever one is
added, changed or removed. The dialog shows each as verified or not, as the DAP server answers. When the DAP server
names the function breakpoint where the program stopped (`hitBreakpointIds` of its `stopped` event), the program stops
at it as at a line breakpoint. A DAP function breakpoint has no log message, so one whose `Suspend` option is unchecked
stops, and LSP4IJ logs and resumes the program.

### Data breakpoints

When the DAP server supports
[data breakpoints](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetDataBreakpoints)
(`supportsDataBreakpoints`), a breakpoint can stop the program when a value changes rather than at a line. While the
program is stopped, right-click a variable in the `Variables` or `Watches` view and choose `Break on Value Change`, or
bytes in the [Memory view](#memory) and choose `Break on Change`.
LSP4IJ asks the DAP server which data that is
([dataBreakpointInfo](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_DataBreakpointInfo)),
by the variable's name and its container, or by the address and the number of the bytes. When the DAP server can't watch it, the debug tool window shows the reason
which the DAP server gives, and no breakpoint is added. Otherwise a `DAP Data Breakpoint` is added, named as the DAP
server describes the data, such as `Counter.count`; it stops at writes when the DAP server offers them, and at the
first access type which it offers otherwise.

A data breakpoint has the `Condition`, `Suspend` and logging options of a line breakpoint, and a `Hit condition`, which
the DAP server reads; the hit condition can be changed in the `Breakpoints` dialog. The enabled data breakpoints are
sent to the DAP server which named their data, all of them again whenever one is added, changed or removed, and the
dialog shows each as verified or not, as the DAP server answers. When the DAP server names the data breakpoint where the
program stopped (`hitBreakpointIds` of its `stopped` event), the program stops at it, and the `description` of the
`stopped` event, which says what changed, such as `Counter.count changed from 0 to 2`, is shown where it stopped.

The DAP server says whether the data of a data breakpoint stays the same in a later debug session (`canPersist`). When
it doesn't, as for most DAP servers, the data breakpoint is removed when its debug session ends, so that it is neither
saved with the project nor sent to a later debug session. When it does, the data breakpoint is kept, and sent to the
later debug sessions of the same DAP server.

### Exception breakpoint

Some DAP servers support exception breakpoints. If so, you must first run the configuration process, 
which starts the DAP server and retrieves the list of available exception breakpoints. 
This list is accessible through the `Exception Breakpoints` menu:

![DAP exception breakpoints](./images/DAP_exception_breakpoints.png)

The first time, the selected exception breakpoints 
are based on the default configuration provided by the DAP server.

You can then select or deselect the exception breakpoints you want to use.

An exception breakpoint which the DAP server allows to be conditional (`supportsCondition`) can be given a condition
in the `Condition` column, such as the exception types to stop at; until then, the column shows what the DAP server
says the condition means. The condition is sent with the
[exception filter options](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_ExceptionFilterOptions)
when the DAP server supports them (`supportsExceptionFilterOptions`), and kept with the selected exception breakpoints.

The run configuration keeps the exception breakpoints and the conditions which you choose in its debug sessions: they
are stored with it, also in a shared file, a copy of it has them, a rename keeps them, and they go when it is deleted.
The settings of the IDE also keep your last choice for each debug adapter which isn't shared with the project: a run
configuration which uses it has that choice, and doesn't change when you debug it, until you change one of its
exception breakpoints. It uses its own ones only with the debug adapter which you chose them with. An LSP4IJ before
0.31.0 kept them under the name of the run configuration, in the settings of the IDE: the run configuration takes a
copy of those when it is read without its own.

Take a sample JavaScript file containing an error:

![DAP exception breakpoint / Syntax error](./images/DAP_exception_breakpoint_sample.png)

In this example, no breakpoints are defined. 
However, when you start the DAP server, it stops at the line with the line error:

![DAP exception breakpoint / Syntax error](./images/DAP_exception_breakpoint_sample_stop.png)

This happens because `Caught Exceptions` is selected.

Where the program stops at an exception, an error hint shows the exception. When the DAP server supports the
[ExceptionInfo](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_ExceptionInfo) request
(`supportsExceptionInfoRequest`), the hint shows the exception's id, or its type name when it has no id, its
description, and the first 10 lines of its stack trace. Otherwise, or when the DAP server doesn't answer within a
second, the hint shows the `text` and `description` of the `stopped` event.

###  Smart Step Into

[Smart Step Into](https://www.jetbrains.com/help/idea/stepping-through-the-program.html#smart-step-into) is available
if the DAP server supports [StepInTargets](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_StepInTargets).

When you're stopped at a breakpoint on a line with multiple function calls, press **Shift+F7** (or select **Smart Step Into** from the debug menu).
A popup will appear showing all available functions you can step into. 
Use the arrow keys to navigate between functions, and press **Enter** to step into the selected one.
You can also click directly on a function name in the editor.

For example, on this line:
```python
result = multiply(add(x, y), subtract(x, y))
```

Smart Step Into will let you choose between `multiply`, `add`, and `subtract`.

The feature also handles duplicate function names on the same line correctly. For instance:
```python
result = add(1, 2) + add(3, 4)
```

Each `add` call will be highlighted separately, allowing you to step into the specific occurrence you want.

Here's a demo with [Python Debugpy](./user-defined-dap/python-debugpy.md) which supports [StepInTargets](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_StepInTargets):

![DAP Smart Step Into](./images/DAP_SmartStepIntoDemo.gif)

### Step only the current thread

A step resumes every thread of the program while the stepping thread runs to its next stop. When the DAP server
supports single thread execution requests (`supportsSingleThreadExecutionRequests`), the settings of the debug
session's toolbar have `Step Only the Current Thread`, as the Java debugger's `Resume only the current thread`
option. When it is selected, `Step Over`, `Step Into`, `Smart Step Into` and `Step Out` send
[singleThread](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Next), so the DAP server
resumes only the thread that steps while the other threads stay stopped, as the `Threads` tab shows. `Resume Program`
still resumes every thread. The choice holds for the debug session. When the DAP server refuses a step or
`Resume Program`, as one which can't resume a thread alone may, the console shows why, and the program stays stopped
where it was.

### Step back and reverse continue

When the DAP server supports running the program backwards (`supportsStepBack`), the debug session's toolbar has
`Step Back` and `Reverse Continue` after `Step Out`, and so does the `Run | Debugging Actions` menu. While the program
is stopped, [Step Back](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_StepBack) steps
the current thread back, and
[Reverse Continue](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_ReverseContinue)
runs the program backwards until it stops, such as at a breakpoint. `Step Back` steps by instruction while the
disassembly is shown, and both resume only the current thread when `Step Only the Current Thread` is selected, as the
other steps do. They have no default shortcut: you can assign one in `Settings | Keymap`.

A DAP server may announce the capability only once the program runs, as CodeLLDB does for a launch configuration with
`"reverseDebugging": true`, and Delve when its backend is [rr](https://rr-project.org/), which records programs on
Linux. rdbg, the Ruby debugger, steps back once `record on` is typed in the Debug console. When the DAP server refuses,
the console shows why, and the program stays stopped where it was.

### Jump to cursor

When the DAP server supports the
[gotoTargets](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_GotoTargets) and
[goto](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Goto) requests
(`supportsGotoTargetsRequest`), as debugpy and CodeLLDB do, `Jump to Cursor` follows `Run to Cursor` in the context
menu of the editor and in the `Run | Debugging Actions` menu. While the program is stopped, it makes the current thread
go on at the line of the caret, without running the code in between, as VS Code's `Jump to Cursor` does: a line can be
skipped, or run again, without a restart. `Run to Cursor` runs the code in between, and only forward.

When the line has several targets, a popup lets you choose one by its label. When it has none, a balloon says so. When
the DAP server refuses, as debugpy does for some lines, the console shows why, and the program stays stopped where it
was. It has no default shortcut: you can assign one in `Settings | Keymap`.

### Terminate a thread

When the DAP server supports the
[terminateThreads](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_TerminateThreads)
request (`supportsTerminateThreadsRequest`), the context menu of the debug session's `Threads` tab has
`Terminate Thread`, which asks the DAP server to terminate the selected threads:

![Terminate Thread](./images/DAP_terminate_thread.png)

The DAP server then reports each thread that ended, which the tab shows as `exited`:

![A terminated thread](./images/DAP_terminate_thread_exited.png)

The context menu of the `Frames` view has `Terminate Thread` too, which terminates the thread of the selected frame.

![Terminate Thread in the Frames view](./images/DAP_terminate_thread_frames.png)

The `Threads` tab shows the threads of the DAP session that stopped last, which can be a child session that the DAP
server started with
[startDebugging](https://microsoft.github.io/debug-adapter-protocol//specification.html#Reverse_Requests_StartDebugging),
and `Terminate Thread` terminates them in that session. For a DAP server which doesn't support the request, as
debugpy, vscode-js-debug and Delve don't, the menu item isn't shown.

Each row of the `Threads` tab shows whether its thread is `running`, `stopped` or `exited`, with its icon, as the DAP
server's [stopped](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Stopped),
[continued](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Continued) and
[thread](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Thread) events and the
session's resumes and steps say. When the DAP server says why a thread stopped, in the `description` of its `stopped`
event, or in its `text`, the row shows it, as in `main [stopped: The condition cannot be evaluated]`, and the `Frames`
view shows it after the name of the thread, whatever the reason of the stop (since LSP4IJ 0.31.3). When the DAP server
stops a thread without `allThreadsStopped`, the other threads
stay as they were, running until it says otherwise, as in VS Code. When a thread other than the one where the session
is suspended continues alone (`allThreadsContinued: false`), the session stays suspended, and the `Frames` view shows
`Frames not available: the thread is running` for that thread instead of the frames of its stop, or
`Frames not available: the thread has exited` once it has exited. When that thread was
selected, the selection moves to the top frame of the thread where the session is suspended, which the `Variables`
view, the execution point, `Step` and `Resume` then follow.

## Restart Debug Session

When the DAP server supports the
[Restart](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Restart) request
(`supportsRestartRequest`), the toolbar of the debug session shows **Restart Debug Session**. It restarts the program in
the same session: the DAP server ends the program and starts it again, with the configuration resolved again, and the
session, its tab and its console stay, without a new start of the DAP server. When the DAP server can't restart the
program, the console shows why, and the session stays as it was. The **Rerun** button still runs the configuration again
in a new session.

When the DAP server ends a session with a
[terminated](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Terminated) event that asks
to restart it (`restart`), the configuration runs again, as **Rerun** does, and its `launch` or `attach` request sends
the value of `restart` as `__restart`.

## Reset Frame

When the DAP server supports the
[RestartFrame](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_RestartFrame) request
(`supportsRestartFrame`), **Reset Frame** restarts the execution of a stack frame while the program is stopped. It is
available in the context menu of the `Frames` view, with the icon shown when hovering a frame, and in the
`Run | Debugging Actions` menu, for each frame that the DAP server doesn't mark as one that can't be restarted
(`canRestart` set to `false`).

The program runs until the DAP server sends a
[stopped](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Stopped) event with the reason
`restart`, which stops it in the restarted frame. When the DAP server can't restart the frame, the console shows why,
and the program stays stopped where it was.

## Inline value

The values of the variables are displayed inline, but a DAP server gives only their values, not their positions.

When a language server of the stopped file supports
[textDocument/inlineValue](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_inlineValue)
(`inlineValueProvider`), LSP4IJ asks it where the variables are, up to the stopped line, and shows the value of each
variable that it names at the last line where it names it, before or on the stopped line (see
[implementation details](../LSPSupport.md#inline-value)).

Otherwise, and for the variables that the language server doesn't name, LSP4IJ uses the syntax highlighting information
from the editor (TextMate or others), which is not perfect.

The debugger computes inline values only for the variables it shows, so the group of the frame's local variables (the
scope that the DAP server presents as `locals`, or else its first scope) is expanded when the frame is shown.

Here a de demo with JavaScript:

![DAP inline value](./images/DAP_inline_value_demo.gif)

## Evaluate expression

Evaluate expression is available by consuming the [Evaluate request](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Evaluate) 

![Evaluate expression](./images/DAP_debugging_evaluate.png)

### While the program runs

While the program runs, there is no stack frame to evaluate in. `Evaluate Expression` (`Alt+F8`, or `Run | Debugging Actions | Evaluate Expression...`) is then still available, and sends an [Evaluate request](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Evaluate) without `frameId`, with the context `repl`: as DAP says, the expression is then evaluated in the global scope.

* It is only sent when you evaluate: the program is neither paused nor resumed for it, hovering over code doesn't evaluate while the program runs, and an evaluation is never repeated, as an expression may change the program.
* `Quick Evaluate Expression` (`Ctrl+Alt+F8`, or `Alt`+click) on a selection also evaluates while the program runs: IntelliJ takes the expression from the selection, as an explicit action of yours.
* Whether the debug adapter evaluates while the program runs is up to it, and DAP has no capability which says so. vscode-js-debug evaluates in the JavaScript context of the program, debugpy in a namespace of its own, and lldb-dap refuses while the program runs. The result, or the error of the debug adapter, shows in the dialog, as for an evaluation in a stack frame. Pause the program, or stop at a breakpoint, to evaluate in a stack frame.
* A debug adapter which takes the lines of the Debug console as the program's input while it runs can't tell such an evaluation from a typed line, which is the same request. A plugin which provides such a debug adapter turns evaluation while the program runs off: `Evaluate Expression` is then not available until the program stops.
* A result with children can be expanded until the program stops or resumes, as the debug adapter's references are valid until then. It can't be set, as it belongs to no stack frame.
* When the debug adapter doesn't answer within 30 seconds, the dialog says so: whether the expression ran, and its result, are unknown. The evaluation also ends when the debug session ends. A debug adapter which supports the `cancel` request is then asked to stop evaluating, which it may not do; an answer which comes later is dropped. Closing the dialog doesn't end the evaluation: it ends with the answer, the timeout or the end of the debug session, and its result isn't shown.
* When the program is suspended, the selected stack frame evaluates, with its `frameId`, as before: a suspended session without a selected frame offers no `Evaluate Expression`, and a failed evaluation in a frame is never sent again without it.
* A debug adapter which starts child sessions (`startDebugging`), as vscode-js-debug does for each JavaScript target, evaluates in its only live child session: the session of the process or the page, not the one of a worker or an iframe below it. Below a child session which ended, its live child sessions count instead. With several, which one you mean is unknown: pause the program in the one to evaluate in.
* A line typed in the Debug console while the program runs goes to the same DAP session, as an `evaluate` request without `frameId` with the context `repl`, and its result, or the debug adapter's error, shows in the console. With several such sessions, the console says that which one you mean is unknown. When the program is suspended, a line is evaluated in the selected stack frame.

### Completion

If debug adapter [supports the `completions` request](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_Capabilities),
completion should be available in the expression editor by consuming the
[Completion request](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Completions):

![Completion](images/DAP_debugging_completion.png)

### Debug console

A line typed in the debug session's `Console` is sent to the DAP server as an
[Evaluate request](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Evaluate) with the
context `repl`, as VS Code's Debug Console sends it: in the selected stack frame when the program is stopped, and
without a frame when it runs. The console prints its result, or the DAP server's error. The lines are sent one after
the other, in the order they were typed, an empty line too, so that a DAP server which takes the program's input over
the debug connection can take each line as the program's input while it runs.

## Hexadecimal values

When the DAP server supports value formatting (`supportsValueFormattingOptions`), the context menu of the Variables and
Watches views has `Show Values as Hexadecimal`, which asks the DAP server for numbers in hexadecimal
([ValueFormat](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_ValueFormat)) in the
variables, evaluations and set values of the debug session, and shows the values again.

## Large variables

A variable with more than 100 indexed children, such as a large array, whose
[Variable](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_Variable) says how many it has
(`indexedVariables`), shows its first 100 and a `...` node with how many more there are. Opening the node asks the
DAP server for the next 100 ([`variables`](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Variables)
with `filter` `indexed`, `start` and `count`), so a large variable is read a page at a time. Its named children, when
it says it has any (`namedVariables`), are asked for first. As DAP specifies, a page with fewer children than asked for
is the last one, as when an array has shrunk since the DAP server described it.

## Lazy variables

A variable which the DAP server marks as lazy
([presentationHint.lazy](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_VariablePresentationHint)),
such as a property computed by a getter, is shown with a `Show value` link instead of its value, since getting the value
may run code. Clicking the link asks the DAP server for the value, which then replaces the link and can be expanded.
`Jump to Source` then opens the [declaration](#jump-to-value-source) of the value, or, when the DAP server gives the
value none, the declaration of the lazy variable. [`Set Value...`](#set-value) on a lazy variable whose value isn't shown
asks for the value first, as the link does, shows it, and starts from it rather than from the placeholder; if the DAP
server doesn't give it, `Set Value...` starts empty. Once the program has run since the lazy variable was shown, neither
the link nor `Set Value...` asks for its value: the DAP server may have given its reference to another variable since.

A lazy variable whose value is shown keeps showing it when the variables are listed again while the program stays
stopped, as after `Set Value...`: its value is asked for again, and shows what the program now gives, as the new value
of a property whose setter was called. At the next stop, it is shown with the link again.

## Jump to value source

When the DAP server gives a value the location of its source
([valueLocationReference](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_Variable)), such
as the definition of the function which a variable holds, as vscode-js-debug does for a function and lldb-dap for a
function pointer, the context menu of the Variables and Watches views has `Jump to Value Source`. It asks the DAP server
where that is, with the [Locations request](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Locations),
and opens the source at the line and column of the answer: a source with a path in its file, and one with a
`sourceReference` in the text that the DAP server gives for it, read-only. VS Code shows such a value as a link.

The result of an expression, as `Evaluate Expression` shows it, and a value set with `Set Value...`, have the location
which the DAP server gives with them. `Jump to Value Source` is shown only for a value with a location, and is enabled
while the program is suspended, since the DAP server's reference is valid only until the program resumes. When the DAP
server answers with an error or without a location, or the file of the location isn't found, a notification says so.

`Jump to Source` on a variable opens its declaration when the DAP server gives the variable the location of its
declaration ([declarationLocationReference](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_Variable)),
as lldb-dap does: it asks the DAP server where that is, with the Locations request, and opens the source at the line
and column of the answer, as `Jump to Value Source` does. DAP gives a declaration to a variable only, not to the result
of an expression. For a variable without one, when the DAP server answers with an error or without a location, or not
within 3 seconds, and when the program has run since the variable was shown, `Jump to Source` goes, as before, to where
the name of the variable is found in the file of its stack frame, up to the frame's line. The
[inline values](#inline-value) are always shown there, never at the declarations.

## Set value

If debug adapter [supports setting a variable to a value](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_Capabilities),
the `Set Value...` contextual menu should be available: 

![Set Value/Menu](images/DAP_debugging_setValue_menu.png)

You should edit the variable:

![Set Value/Edit](images/DAP_debugging_setValue_edit.png)

the edit apply will consume the
[SetVariable request](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetVariable):

The result of an expression, as `Evaluate Expression` and the value popup of an expression in the editor show it, has
no container for the SetVariable request to name. When the debug adapter supports the
[SetExpression request](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetExpression)
(`supportsSetExpression`), `Set Value...` assigns the new value to the expression with it; otherwise `Set Value...`
isn't available for the result. The variables inside the result are set as any other variable.

When the debug adapter supports the SetExpression request but not the SetVariable request, a variable is set with the
SetExpression request, which assigns the new value to the expression that the debug adapter gives for the variable
(`evaluateName`); a variable without one doesn't offer `Set Value...`. A [lazy variable](#lazy-variables) is assigned to
the `evaluateName` of its value once it is shown, if that has one. When the debug adapter supports both requests,
variables are set with the SetVariable request, as in VS Code.

A variable or the result of an expression which the debug adapter marks as read-only (the `readOnly` attribute of its
[presentationHint](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_VariablePresentationHint))
doesn't offer `Set Value...`. Neither does the result of an expression which the debug adapter marks as lazy (`lazy`),
as VS Code treats a lazy value as read-only: the result is shown with the placeholder value which the debug adapter
gives, and the variable inside it, which gives the value, can be set.

`Set Value...` says why it doesn't set a value which it offers when:
* the program has run since the value was shown, as a result in `Evaluate Expression` once a step has started: the
  value belongs to a stack frame whose id the debug adapter may give to another frame when the program stops again.
  Evaluate the expression again to set it. When the debug adapter says that another thread continued alone
  (`allThreadsContinued: false`), the values of the threads which stay stopped can still be set, and those of the
  thread which continued can't.
* the debug adapter marked the value as read-only since it was shown, as the value of a lazy variable once it is shown,
  or no longer supports setting it.

The Watches view doesn't offer `Set Value...`: there, editing a watch changes its expression.

## Console output

The `Console` tab shows the output that the DAP server sends with the
[output](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Output) event, such as the
program's standard output and error:

* **Colours**: LSP4IJ tells the DAP server that it shows ANSI styles (`supportsANSIStyling`), so the console shows the
  colours and bold of the output, as a run console does, instead of their escape sequences. Text without a style keeps
  the colour of its category, such as red for the standard error.
* **Groups**: the output of a group, as `console.group()` gives in JavaScript, is indented by 2 spaces per level below
  the header of the group, and folds under it: `...` at the end of the header line expands or collapses it. A group
  which starts collapsed (`startCollapsed`), as `console.groupCollapsed()` gives, is folded, and stays folded while its
  output comes, until you expand it.
* **Telemetry**: the output of the category `telemetry`, which DAP sends to telemetry instead of the client, isn't
  shown.
* **Source links**: when the DAP server gives the source of an output, a link after it, such as `app.js:12`, opens the
  source at that line. When the DAP server gives only a location reference (`locationReference`), the link is
  `Jump to Value Source`, which asks the DAP server where the source is when it is clicked, as long as the program
  hasn't stopped or resumed since the output.
* **Structured output**: when the output is a value, as an object that the program logs with `console.log()` gives
  with vscode-js-debug (`variablesReference`), a link `Show Value` after it shows the tree of the value in a popup,
  whose children the DAP server gives as you expand them, as long as the program hasn't stopped or resumed since the
  output: DAP keeps the value's references only until then, so the tree then says that the program has run, without
  asking the DAP server. Structured output without text, such as a line end alone, still gets the link.
* **The DAP server's own process**: the console also shows what the process of the DAP server writes to its standard
  error, and to its standard output while it starts, such as `Debug server listening at 127.0.0.1:55125`. A DAP server
  that talks over a socket keeps its standard output in the console. A DAP server that talks over its process's
  standard input and output, as debugpy's adapter does, writes the DAP messages there, which only the DAP client reads:
  once the client talks to it, its standard output isn't shown, whatever the `Trace` setting, as in VS Code. The DAP
  messages show only in the [`DAP Trace` tab](#dap-server-traces).

## Debugged process

When the DAP server tells which process it debugs, with the
[process](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Process) event, as debugpy,
lldb-dap, Delve, netcoredbg and GDB do, the `Console` tab shows it on a line of its own: its name, usually the path of
the program, and as far as the event gives them, its PID, `remote` when it doesn't run on the DAP server's computer,
and whether the DAP server launched it or attached to it.

![Debugged process](./images/DAP_process_event.png)

In launch mode the process of the debug session is the DAP server's own, so this line is where the program's PID
shows, to attach a profiler to it or to find it in a list of processes. The line of a child session, which the DAP
server starts with
[startDebugging](https://microsoft.github.io/debug-adapter-protocol//specification.html#Reverse_Requests_StartDebugging),
ends with the name of that session.

## Loaded sources and modules

When the DAP server reports the sources it has loaded (`supportsLoadedSourcesRequest`), the debug tab gets a
`Loaded Sources` tab the first time it reports any. It lists each source with its path, as the
[loadedSources](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_LoadedSources) request
gives them at the first stop, and as the
[loadedSource](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_LoadedSource) event adds,
changes and removes them. Double-clicking a source, or Enter, opens it: a source with a path in its file, and one with
a `sourceReference` in the text that the DAP server gives for it, read-only. A source with a `sourceReference`, from
here, a stack frame or a jump, opens in an editor tab of its own, named after the source, also when sources share a
name, as scripts evaluated with `eval` often do, as long as their `sourceReference`s differ. Two sessions of the same
run configuration, such as two child sessions started with `startDebugging`, that give the same name and
`sourceReference` to their sources share one tab, which shows the text loaded last.

When the DAP server reports its modules (`supportsModulesRequest`), a `Modules` tab lists each module's name, version
and path, and whether it is user code, as the
[modules](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Modules) request gives them at
the first stop and the [module](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Module) event
updates them.

## Run In Terminal

If the DAP server supports the [Run In Terminal](https://microsoft.github.io/debug-adapter-protocol/specification.html#Reverse_Requests_RunInTerminal) request, **LSP4IJ** can handle it automatically.  
This feature allows launching a debug session in either the `integrated terminal` or an `external terminal`.

Most DAP servers let you choose which terminal to use through the `console` field in the launch parameters:

- `"console": "integratedTerminal"` → Use the IDE's integrated terminal
- `"console": "externalTerminal"` → Open a separate external terminal window

The [VS Code JS Debug](./user-defined-dap/vscode-js-debug.md) adapter supports `Run In Terminal`. Below are two sample configurations:

### Integrated terminal

Here a sample with VSCode JS Debug and `integratedTerminal`:

```json
{
  "type": "pwa-node",
  "name": "Launch JavaScript file",
  "request": "launch",
  "program": "${file}",
  "cwd": "${workspaceFolder}",
  "console": "integratedTerminal"
}
```

![Run In Terminal integrated](./images/DAP_runInTerminal_integrated.png)

### External terminal

Here a sample with VSCode JS Debug and `externalTerminal`:

```json
{
  "type": "pwa-node",
  "name": "Launch JavaScript file",
  "request": "launch",
  "program": "${file}",
  "cwd": "${workspaceFolder}",
  "console": "externalTerminal"
}
```

![Run In Terminal external](./images/DAP_runInTerminal_external.png)

The external terminal is:

- on **Windows**, `cmd.exe`;
- on **Linux**, the first terminal found among `gnome-terminal`, `konsole`, `xfce4-terminal`, `xterm` and other common ones;
- on **macOS**, a new window of Terminal, which runs your login shell and stays open once the program ends. The first time, macOS asks whether the IDE may control Terminal: if you don't allow it, the debug adapter gets the error of `osascript`, `Not authorized to send Apple events to Terminal`.

### Arguments interpreted by the shell

A debug adapter can ask for the arguments of its `runInTerminal` request to be interpreted by the shell (`argsCanBeInterpretedByShell`), as LSP4IJ announces that it supports (`supportsArgsCanBeInterpretedByShell`). **LSP4IJ** then gives them to the shell of the terminal as they are, unquoted, in the integrated terminal and in the external terminals, so that their redirections, variables and globs work, as with a launch configuration whose arguments hold `> out.txt` or `$HOME`. Their variables have the values of the environment of the request. In the Terminal window of macOS, `/bin/sh` interprets them, whatever your login shell is.

Otherwise, as VS Code does, **LSP4IJ** quotes each argument for the shell of the terminal (sh, bash, zsh or fish, `cmd.exe`, PowerShell), so that the program gets it as it is, with its spaces, quotes, `$`, `;`, `&` or `*`. An argument which is `<` or `>` alone stays a redirection. `cmd.exe` still expands `%VARIABLE%`.

## Memory

If the DAP server [reads memory](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_ReadMemory), `View Memory` in the context menu of a variable, a watch, or a value of the Evaluate dialog opens the memory of the value in an editor tab, when the DAP server gives it a memory reference, as lldb-dap and CodeLLDB do for C or Rust, and vscode-js-debug for a Node.js `Buffer`.

Each row of the Memory view is an address, then 16 bytes in hexadecimal, then the same bytes in ASCII. The rows start at addresses that are multiples of 16.

![Memory view](./images/DAP_memory_view.png)

Here, CodeLLDB debugs a Rust program which stopped after `buf[7] = b'W'` and `len = 14`: the view marks the two bytes that changed since the stop before.

- The view opens on the row of the memory reference, which it highlights, and shows the 64 KiB before it and the 64 KiB from it. It reads the memory 4 KiB at a time as you scroll. The bytes that the DAP server can't read show as `??`.
- At each stop, the view reads its bytes again and marks those that changed since the stop before. While the program runs, the view greys out and reads nothing.
- When the DAP server [writes memory](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_WriteMemory), type a byte in hexadecimal, or a character in the ASCII columns, then press Enter: the byte is written, and the Variables view shows the new values. When the DAP server can't write a byte, its error shows beside the toolbar. Otherwise, the view says that it is read-only.
- Type an expression or an address beside the toolbar, then press Enter or `Go to Address`, to open its memory in a tab of its own.
- `Break on Change of 4 Bytes`, in the context menu of the bytes that you select and in the toolbar, stops the program when one of them changes, with a [data breakpoint](#data-breakpoints), when the DAP server can watch a range of memory (`supportsDataBreakpointBytes`), as CodeLLDB does (since LSP4IJ 0.31.3). Select bytes next to each other in a row, or whole rows. How many bytes can be watched depends on the processor and on the DAP server: the `Breakpoints` dialog shows the data breakpoint as not verified when the DAP server can't set it.
- `Refresh` reads the memory again.

Some DAP servers give only the bytes of the value. vscode-js-debug numbers the bytes of a Node.js `Buffer` from 0, and the bytes around them are unreadable. Its memory references are valid only until the program continues: at the next stop, the view asks the DAP server for the value again, and goes on with its new memory reference.

![Memory view of a Node.js Buffer](./images/DAP_memory_view_js_debug.png)

## Disassemble

If the DAP server [supports disassembly](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Disassemble), open the Disassembly view from the stack trace context menu: `Open Disassembly View`.

![Open Disassembly View](./images/DAP_open_disassembly_view.png)

The Disassembly view shows the instructions for the current stack frame. You can add breakpoints and step through instructions one by one.

![Disassembly View](./images/DAP_disassembly_view.gif)

You can switch between source files and the Disassembly view at any time to continue step-by-step debugging.

Example: using [CodeLLDB](./user-defined-dap/codelldb.md) to debug a Rust executable built with `cargo build`.

![Disassembly demo](./images/DAP_disassembly_demo.gif)

## Contextual Menu

Click on right button open existing / new DAP run configuration:

![Run/Debug menu](images/DAP_contextual_menu.png)

## DAP server traces

A debug session can show the DAP messages which LSP4IJ and the DAP server send each other, in a tab of their own,
`DAP Trace`, apart from the output of the program in the `Console`:

![The DAP Trace tab of a debug session](./images/DAP_trace_tab.png)

To get the tab, add `Trace` with `Modify options` in the run configuration, and select a level:

- `messages` shows a line for each message, with its time and its name;
- `verbose` shows the content of each message too, folded under this line. `Collapse/Expand All`, in the toolbar of the
  tab, unfolds all of them.

![Set verbose traces](./images/vscode-js-debug/set_traces.png)

The error of a request which failed shows in red below its response. The tab has the messages from the first one on, and
keeps them when the session ends. As in each console of the IDE, the oldest ones go once there are more than 1 MB of
them, which `Override console cycle buffer size` changes, in `Settings | Editor | General | Console`.

## Templates

LSP4IJ provides DAP templates that allow to initialize a given DAP server very quickly:

- [CodeLLDB](./user-defined-dap/codelldb.md) which allows you to debug `Rust` files. Add mappings for the other
  languages that LLDB debugs.
- [Docker: Dockerfile Build Debugging](./user-defined-dap/buildx-dockerfile.md) which allows you to debug the build of a
  `Dockerfile`.
- [EmmyLua Debug Adapter](./user-defined-dap/emmylua-dap.md) which allows you to debug `Lua` files.
- [Erlang edb DAP server](./user-defined-dap/erlang-edb.md) which allows you to debug `Erlang` files.
- [GDB](./user-defined-dap/gdb.md) which allows you to debug `Ada`, `C`, `C++` and `Fortran` files.
- [Go Delve DAP server](./user-defined-dap/go-delve.md) which allows you to debug `Go` files.
- [Godot debug adapter](./user-defined-dap/godot.md) which allows you to debug `GDScript` files.
- [Julia DAP server](./user-defined-dap/julia.md) which allows you to debug `Julia` files.
- [netcoredbg](./user-defined-dap/netcoredbg.md) which allows you to debug `C#`, `F#` and `Visual Basic` files.
- [Perl DAP server](./user-defined-dap/perl-dap.md) which allows you to debug `Perl` files. 
- [Python Debugpy DAP server](./user-defined-dap/python-debugpy.md) which allows you to debug `Python` files.
- [Ruby rdbg DAP server](./user-defined-dap/ruby-rdbg.md) which allows you to debug `Ruby` files.
- [Swift DAP Server](./user-defined-dap/swift-lldb.md) which allows you to debug `Swift` files.
- [VSCode JS Debug DAP Server](./user-defined-dap/vscode-js-debug.md) which allows you to debug `JavaScript/TypeScript` files, in Node.js and in Chrome.

To create a DAP server from a template, click `Choose template...` in the `New Debug Adapter Server` dialog, which the
`+` of the [DAP settings](#dap-settings) and `New…` of a [run configuration](#debug-adapter) open. Each row shows the
languages of a template, the name of its DAP server, as `Delve`, and its id, sorted by the languages, and its tooltip
has the name of the template, a description, and a table of its languages, its files, and whether LSP4IJ installs the
DAP server or only finds the one you install. Typing searches, as the bottom of the popup says: the search finds a
template by its languages, the name of its server, its name, its id, or the languages, file types and file name patterns
of its mappings: `rust` finds `CodeLLDB`. The search shows first the templates whose first language is what you typed,
then those which have it among their languages, then those of whose languages it finds a part, then those whose server,
name or id it finds, and last those which it finds only by their mappings. A row whose columns don't show what the
search matched shows it after the id: the name of the template, else a file name pattern, as `*.cgi` for `c`, else a
file type or a language, shortened with `…` if the popup is too narrow for it. The tooltip highlights what the search
matched too, and shows the files which it matched first. Enter chooses the first one.

### Custom template

As for a [language server](../UserDefinedLanguageServer.md#custom-template), a DAP server can be created from a
template folder of your own, with the structure of a [template descriptor](#template-descriptor): a `template.json`,
which is the only file required, the debug configurations, in the files whose names start with `launch.` or `attach.`,
and an `installer.json`. Choose the folder with one of these:

- `Import template...`, next to `Choose template...`, in the `New Debug Adapter Server` dialog;
- `Import...` in the toolbar of the [DAP settings](#dap-settings);
- `Import…`, next to `New…`, in a [run configuration](#debug-adapter), which then uses the created DAP server.

The `New Debug Adapter Server` dialog shows the values of the template, and creates the DAP server only once you
confirm it. If a user-defined DAP server has the name of the template already, the dialog proposes the name followed by
a number, as `Go - Delve (2)`. A folder without a `template.json`, a folder with a file which isn't valid, as a
`launch.json` which isn't JSON, which the error names with the place in it, or a template which needs a newer LSP4IJ
(`minLsp4ijVersion`), is refused with an error which says why. A `socket` in `template.json`, which the folder of a
[debug adapter of the project](#debug-adapters-of-the-project) has when its command and its log pattern don't give its
transport, gives the `Transport` of the DAP server; without one, they give it, as for a bundled template.

A DAP server created from a template remembers the id of the template, which the settings store, as a user-defined
language server does: unlike the id of the DAP server, which is random, the id of a template is the same in every IDE.
A DAP server which an LSP4IJ before 0.31.0 created from a template didn't store it: it gets the id which its installer
has, if that is exactly the id of a template of LSP4IJ, as `python-debugpy`, or the id which the installer of that
template had before LSP4IJ 0.30.3: `debugpy` for `python-debugpy`, `vscode-js-debug-installer` for `vscode-js-debug`,
`erlang-edb-installer` for `erlang-edb` and `perl-dap-installer` for `perl-dap`.

[Compare with template](#compare-with-template), in the settings of a DAP server created from a template, shows what
differs from the template which this LSP4IJ has, and [Template updates](#template-updates) tell when a later LSP4IJ
improved it.

### Exporting debug adapters

Since LSP4IJ 0.31.2, `Export selected Debug Adapter Server(s)` and `Export All`, in the toolbar of the
[DAP settings](#dap-settings), write the selected, or all, user-defined debug adapters to a zip, with a folder for each,
named after the debug adapter, as the [export of the language servers](../UserDefinedLanguageServer.md#exporting-templates)
does. `Export All` exports those which the project shares and those of the IDE. Apply the changes of their pages first:
both are disabled until then. The save dialog starts in the folder of the project, and suggests a name with the date of
the export, as `lsp4ij-dap-export-2026-12-25.zip`.

Extract the zip, and choose the folder of a debug adapter with `Import...` (see [Custom template](#custom-template)):
the `New Debug Adapter Server` dialog shows its values, and creates a debug adapter with them once you confirm it. A
folder has:

- `template.json`, with the `name`, the link (`url`), the command as the `default` of `launch`, the `connectTimeout`
  and the `debugServerReadyPattern`, the `socket` when the command and the log pattern don't give the transport, the
  `attach` address and port, and the mappings. It has no `id`, so that the import makes a new debug adapter, and no
  template id: the imported debug adapter is linked to the template whose installer it has, if any, as the IDE links
  a debug adapter stored without a template id. A debug adapter of the project also has the commands of the other
  operating systems which its folder has.
- the debug configurations, in files whose names start with `launch.` or `attach.`. When the default debug
  configuration of a debug mode, the first one, isn't the first by the names of the files, `template.json` names its
  file in `defaultLaunchConfiguration` or `defaultAttachConfiguration`, which `Import...` takes, as the folder of a
  [debug adapter of the project](#debug-adapters-of-the-project) does. If it names no file, the dialog warns of it,
  and the first one by name is the default.
- `installer.json`, when the debug adapter has an installer.

The paths of your home directory in the installer and the debug configurations are written as `$USER_HOME$`, and
those of the project, for a debug adapter of the project, as `$PROJECT_DIR$`, so that the export works on every
machine. The environment variables of a debug adapter aren't exported, as for a language server.

### Template descriptor

A DAP template is a folder in
[`templates/dap`](https://github.com/redhat-developer/lsp4ij/tree/main/src/main/resources/templates/dap) with these
files, of which only `template.json` is required:

- `template.json`: the DAP server, its command and its file mappings.
- `installer.json`: the [installer](../Installer.md) of the DAP server.
- each file whose name starts with `launch.` or `attach.`, such as `launch.json` or `attach.tcp.json`: a launch or an
  attach configuration, with its DAP parameters, named by its `name`. A run configuration offers them in
  `Debug configuration:`, those of its debug mode, and uses the first one of its debug mode when you choose the debug
  adapter (see [Predefined configurations](#predefined-configurations)), and the `Attach` debug mode for a template with
  attach configurations only (see [Debug Mode](#debug-mode)). The `Configuration` tab of the debug adapter in the
  settings shows them too, and selects the `Attach` debug mode for such a template as well. They come in the order of
  the names of their files, except the one which `defaultLaunchConfiguration` or `defaultAttachConfiguration` of
  `template.json` names by its file, as `"defaultLaunchConfiguration": "launch.tests.json"`, which comes first of its
  debug mode: an [export](#exporting-debug-adapters) names it so when the default isn't the first by name.

The [Go Delve template](https://github.com/redhat-developer/lsp4ij/tree/main/src/main/resources/templates/dap/go-delve)
has these fields in its `template.json`:

```json
{
  "id": "go-delve",
  "name": "Go - Delve",
  "launch": {
    "default": "dlv dap"
  },
  "debugServerReadyPattern": "DAP server listening at: ${address}:${port}",
  "attach": {
    "port": "$port"
  }
}
```

| Field                     | Value                                                                                                                                                                                                       | Default                                                                                |
|---------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------|
| `id`                      | the id of the template                                                                                                                                                                                      | none                                                                                   |
| `name`                    | the name of the DAP server                                                                                                                                                                                  | none                                                                                   |
| `language`                | the languages of the template, as `"Rust, C, C++, Zig"`, which the first column of the `Choose template...` popup shows, by which the popup sorts the templates, and which its search finds. It is only shown: the files of the DAP server are those of its mappings | none: the popup shows the `name` and the `id`, and sorts the template by its `name`    |
| `type`                    | the name of the DAP server, as `"Delve"` for the Go debugger, which the second column of the `Choose template...` popup shows, and which its search finds. Leave it out when the `id` already reads as that name, as `netcoredbg`; give it when only the case differs, as `CodeLLDB` for `codelldb` | none                                                                                   |
| `description`             | one sentence about the DAP server, which the tooltip of its row in the `Choose template...` popup shows, with its `name`, its `language`, its files and whether it has an installer                                                    | none                                                                                   |
| `url`                     | the page of the instructions, which the `Server` tab links                                                                                                                                                  | `https://github.com/redhat-developer/lsp4ij/tree/main/docs/dap/user-defined-dap/<id>.md` |
| `dev`                     | `true` lists the template only when the IDE runs with `idea.plugin.in.sandbox.mode`                                                                                                                         | `false`                                                                                |
| `launch`                  | the `Command` of the DAP server, by OS: `windows`, `mac`, `unix` (Linux and other Unix systems), and `default` for an OS without one                                                                         | none, as for a DAP server which LSP4IJ only attaches to                                |
| `env`                     | the environment variables, read only with a `launch`: `variables`, an object of names and values, and `includeSystemEnvironmentVariables`, `true` to pass the IDE's environment variables too               | `includeSystemEnvironmentVariables` is `false` when `env` doesn't set it               |
| `connectTimeout`          | the `Timeout(ms) before readiness`: above 0, the client waits this many milliseconds before it connects                                                                                                     | 0                                                                                      |
| `debugServerReadyPattern` | the `Log pattern before proceeding`, used when `connectTimeout` isn't above 0. It can take `${address}` and `${port}`, see [LSP4IJ placeholders](#lsp4ij-placeholders)                                    | none                                                                                   |
| `attach`                  | the `address` and the `port` to which an attach connects: a value, or `$` and the path of a value in the attach configuration, as `$port`, or `$connect.host` in the Python Debugpy template, or the same in braces, as `${port}` or `${connect.host}`. Or `startServer`: `true` to start the `launch` command for an attach too, as for a launch, and send it the attach request, for a debug adapter that attaches to the program itself (see [Attach](#attach)) | none; `startServer` is `false`                                                         |
| `fileTypeMappings`        | the files of the DAP server, as in a [language server template](../UserDefinedLanguageServerTemplate.md#fields)                                                                                            | none                                                                                   |
| `languageMappings`        | the files of the DAP server by IntelliJ language, as in a language server template                                                                                                                          | none                                                                                   |
| `minLsp4ijVersion`        | the earliest version of LSP4IJ which reads the template, as `"0.31.0"`: an earlier LSP4IJ, from 0.30.3 on, doesn't create a DAP server from it. See [A minimum version of LSP4IJ](../Installer.md#a-minimum-version-of-lsp4ij) | none: every version reads the template                                                 |
| `lastChanged`             | the release of LSP4IJ of the last change of the mappings, the debug configurations or the installer of the template which its users should get, as `"0.31.1"`: a DAP server created from an earlier release of the template is told of the update (see [Template updates](#template-updates)). `./gradlew updateTemplateVersions` sets it, see [Changing a template](../UserDefinedLanguageServerTemplate.md#changing-a-template) | none: a hash of these values tells that the template changed, but not in which release |
