# User-defined language server

LSP4IJ provides the capability to consume any language server without developing
an IntelliJ plugin via a `User-defined language server`.

![New Language Server Dialog with TypeScript](images/user-defined-ls/typescript-language-server/select_template.png)

The main idea is to: 

 * install the language server and its requirements(ex : `Node.js` to 
execute a language server written in JavaScript/TypeScript), 
 * declare the command that starts the language server.
 * associate the language server with the proper files (identified by IntelliJ Language, File Type or file name pattern)

## New Language Server dialog

In order to create a new `User-defined language server`, you need to open the `New Language Server` dialog, either:

 * with the `+` (`New Language Server...`) in the title bar of the LSP console,
 * or with the `+` on the top of the language server settings:

![New Language Server From Settings](./images/user-defined-ls/NewLanguageServerFromSettings.png)

Once you clicked on either of them, the dialog will appear:

![New Language Server Dialog](./images/user-defined-ls/NewLanguageServerDialogEmpty.png)

When you click the `OK` button, the language server will be created.

`Store in` chooses where: `This IDE`, the default, stores it in the settings of the IDE, for all your projects, and
`This project` stores it in the `.lsp4ij/lsp` folder of the project, which shares it with everybody who uses the
project once the folder is committed. See [Language servers of the project](#language-servers-of-the-project).

![Store in This project](./images/user-defined-ls/StoreInProject.png)

If the language server definition [declares an installer](./Installer.md)
in the [Installer tab](#installer-tab), the installer runs at the first start of the language server: it checks the
installation, installs the language server if the check fails, and then starts it. See
[When the installer runs](./Installer.md#when-the-installer-runs).

You can check the installation again with the `Install if Needed` action, or reinstall the server at any time (e.g. to
fetch the latest version) using the `Reinstall` action, in the toolbar and in the context menu of
`Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers`:

![Install actions](./images/InstallActions.png)

Since LSP4IJ 0.31.2, the LSP console says when a newer release of a server that a GitHub or Maven download installed is
available. See [When the installer runs](./Installer.md#when-the-installer-runs).

### Server tab

The `Server tab` requires the `server name` and `command` fields to be set. A language server which runs already, and
to which LSP4IJ attaches over a socket, needs no command, but its port (see [Transport](#transport)).

The server name can't be one which another user-defined language server, of the IDE or of the project, has: two
language servers of the same name couldn't be told apart, neither in the settings nor in the LSP Consoles. The New
Language Server dialog and the name field of the settings page refuse such a name, and say which, also one which is
typed on the page of another language server and isn't applied yet.

The `Icon` (since LSP4IJ 0.31.3) is shown for the language server in the settings, the LSP Consoles and the status bar.
`Choose Image…` takes it from an SVG or PNG file, and `From URL…` from an `http` or `https` URL. LSP4IJ keeps a copy of
the image, so the file can go, and a URL is downloaded only once, when you enter it. The image can have at most 1 MB, and
an SVG image 256 KB; a PNG image is scaled down. `Use Default` goes back to the icon of the language servers without one.

![Icon of a language server](./images/user-defined-ls/ServerIcon.png)

Without a working directory, the language server runs in the project's directory, and with
[several instances](#several-language-server-instances), each instance in its root, so that it gets the
[environment of that directory](#directory-specific-environment-variables). The empty `Working Directory` field shows
this as `Project directory` or `Root of each instance`. In a project whose directory isn't on disk, the language server
runs in the IDE's working directory. Below the field, a line shows the directory with its macros resolved, and says
when no such directory exists yet: the language server can only start in one that exists, which its installer can still
create. The browse button of the field, as `Open file...` of the `Workspace Folders` tab, opens IntelliJ's file chooser.

A language server created from a template with [inputs](./UserDefinedLanguageServerTemplate.md#inputs) shows them
in an `Inputs` table below the command: what each input is, and its value, which you fill in, and which the command
takes as `${input:id}`. An input marked `(optional)` may stay empty: the argument of the command which takes it is then
left out. One marked `(set by the installer)` is filled in by the installer of the language server, as the path of the
JAR it downloaded; you can still change it. A required input which the command takes is an error while it is empty,
`Fill in: <description>`, and the language server doesn't start until it is filled in.

Here is a sample with the [typescript-language-server](https://github.com/typescript-language-server/typescript-language-server):

![New Language Server Dialog with TypeScript](images/user-defined-ls/typescript-language-server/select_template.png)

#### Environment variables

The environment variables accessible by the process are populated with 
[EnvironmentUtil.getEnvironmentMap()](https://github.com/JetBrains/intellij-community/blob/3a527a2c9b56209c09852ba7bc89d80bc31e1c04/platform/util/src/com/intellij/util/EnvironmentUtil.java#L85) 
which retrieves system variables.

It is also possible to add custom environment variables via the `Environment variables` field:

![Environment Variables](./images/user-defined-ls/EnvironmentVariables.png)

LSP4IJ starts the command directly, without a shell, with these environment variables, and looks the command up in
their `PATH` (see below for a working directory). `sh -c` doesn't add any variables: a non-interactive shell reads no
profile, so it passes on the same environment. Use a shell only for shell syntax, such as `&&`, a pipe or `~`, and give
it the whole command in double quotes, since `sh -c` runs only the argument right after `-c`:

* with `Linux`, `Mac OS`: `sh -c "cd server && ./start --stdio"`
* with `Windows OS`: `cmd /c "cd server && start.cmd --stdio"`

The command in the double quotes can't have double quotes of its own, which LSP4IJ has no escape for (see
[Command](./UserDefinedLanguageServerTemplate.md#command)). With `sh -c`, put a path with a space in single quotes,
which LSP4IJ leaves to the shell: `sh -c "cd '/a b/server' && ./start --stdio"`. `cmd` has no single quotes: put such a
command into a script, and start the script.

##### Directory-specific environment variables

A plugin can set up the environment of a process for its working directory (the `commandLineEnvCustomizer` extension
point), as the [mise](https://mise.jdx.dev/) plugin does from a `mise.toml`, or a
[direnv](https://direnv.net/) plugin from an `.envrc`. The language server's process gets that environment when it starts.
LSP4IJ also looks up the language server's command in the `PATH` of that environment, so that the tool which the
directory selects, such as its version of `node`, is the one that starts.

> [!NOTE]
> - **Working directory**: the environment is the one of the language server's working directory. Without a configured one, that is the project's directory, or with [several instances](#several-language-server-instances) the root of each instance, so a `mise.toml` or `.envrc` there applies. Set a working directory for the environment of another directory. Only a language server without any working directory, as in a project whose directory isn't on disk, gets no directory's environment: its command is looked up in the `PATH` of the environment variables configured here, or else in the IDE's `PATH`.
> - **Precedence**: the directory's environment is applied when the process starts, after the environment variables configured here, so it wins over a variable that both set.
> - **Windows**: with a working directory, a command without its extension, such as `node` or `npx`, is looked up with the extensions in `PATHEXT`, as Windows does, so that the directory's `node.exe` or `npx.cmd` starts.
> - **Tools not bundled**: LSP4IJ doesn't bundle mise or direnv. Install the tool and its IntelliJ plugin. The mise plugin customizes the processes of other plugins only with its `useMiseInAllCommandLines` setting, which is off by default.

#### Macro syntax

You can use [built-in macros](https://www.jetbrains.com/help/idea/built-in-macros.html) in your command. You could, for instance, store the language server in your project (to share it with your team) 
and write a command that references it in a portable way to start it.

That command might look like this:

`$PROJECT_DIR$/path/to/your/start/command`

Here are some useful standard [built-in macros](https://www.jetbrains.com/help/idea/built-in-macros.html) that you can use:

 * `$WORKSPACE_DIR$`: The path to the workspace where the current project belongs. The workspace is the root of the open file hierarchy and can include multiple projects.
 * `$PROJECT_DIR$`: The root of the project where run.json is located. A project is typically a collection of files for developing and building an application such as a Maven or Node.js project.
 * `$USER_HOME$`: User home directory.

LSP4IJ adds a macro of its own, since 0.30.3:

 * `$ProjectLocationHash$`: the name of the project followed by a hash of its location, which IntelliJ gives each
   project, as `lsp4ij5e3f2a1b`. Unlike `$ProjectName$`, it differs for two projects of the same name, as two checkouts
   of a repository, so a language server can keep the data of each project in a folder of its own outside the project,
   as the JDT Language Server template does with `-data "$USER_HOME$/.lsp4ij/lsp/jdt-ls/data/$ProjectLocationHash$"`.

LSP4IJ adds placeholders of its own:

 * `${instanceRoot}`, in the command and the working directory: the root of the language server. With
   [several instances](#several-language-server-instances), it is the root of each instance, and otherwise the
   project's directory, as `$PROJECT_DIR$`. It is also where a language server without a working directory runs. In
   the command, a root with spaces needs quotes, as in `"${instanceRoot}/server.js"`.
 * `${port}`, in the command of a language server that LSP4IJ starts and talks to over a socket: the port of that
   socket, see [Transport](#transport).
 * `${input:id}`, since 0.30.3, in the command of a language server created from a template with
   [inputs](./UserDefinedLanguageServerTemplate.md#inputs): the value of the input of that id in the `Inputs` table of
   the `Server` tab. It is replaced before the macros, so a value can have macros too, such as
   `$USER_HOME$/luau/globalTypes.d.luau`. An optional input which is empty leaves out the argument which takes it.

Here is an example with Scala Language Server's `metals.bat` stored at the root of the project:

![Macro syntax](images/user-defined-ls/Macro.png)

When commands contain macros, or inputs, their resolved value is visible below the `Command` field.

#### Transport

By default, LSP4IJ talks to the language server over the standard input and output (stdio) of its process. A language
server which talks LSP over a TCP socket instead is configured with `Transport: Socket`, in one of three ways:

![Transport](./images/user-defined-ls/SocketTransportModes.png)

* `Attach to a running language server`: the language server runs already and listens on `Host` and `Port`, as when it
  runs in a debugger or inside another application. LSP4IJ doesn't start it, so the environment variables, the
  `Command` and the working directory are hidden, and stopping the language server only closes the connection. Without a host, LSP4IJ connects to the loopback address, `127.0.0.1`, and then to the IPv6 one, `::1`, which a
  language server that listens on `localhost` may get, as Node.js may do. A host is a plain host name or IP address,
  without a scheme, and LSP4IJ tries each of its addresses in turn; the port has its own field. An attach that gets no
  answer within 10 seconds fails. The port is needed, since LSP4IJ can't choose it.
* `Start the language server, LSP4IJ connects to it`: LSP4IJ starts the language server with the `Command`, and
  connects to the port once the language server accepts connections.
* `Start the language server, it connects to LSP4IJ`: LSP4IJ listens on the port and starts the language server with
  the `Command`, which connects to it, as VS Code's socket transport does for a language server started with
  `--socket=<port>`.

When LSP4IJ starts the language server, the `Command` takes the port as `${port}`, and a `Port` of `Auto` lets LSP4IJ
choose a free port each time: the `Command` must then have `${port}`, or the language server can't know the port. A
`Fixed` port can't be 0. A start that gets no connection within 60 seconds fails. For instance, with a language server
built on `vscode-languageserver`:

`node path/to/server.js --socket=${port}`

With `Transport: Standard input and output (stdio)`, LSP4IJ gives no port, so a `Command` with `${port}` gets a
warning, "The command takes ${port}, but stdio gives no port, so the language server gets ${port} as it is. Did you
mean Socket?". It's only a warning, since the command may give the text to a shell of its own: the New Language Server
dialog still enables `OK`, and the settings still save.

A language server whose start fails, as when LSP4IJ attaches to one which doesn't run yet, starts again when a file or
a feature needs it: the first time at once, and then after a pause which doubles from 1 second up to 30 seconds. After
20 failed starts within 10 minutes, LSP4IJ disables it, and a notification says so, with the error of the last start
and an `Enable and Start` action. The LSP Consoles show it as `disabled after 20 failed starts`, and offer
`Enable and Start` too.

![Socket transport](./images/user-defined-ls/SocketTransport.png)

An [installer](#installer-tab) which sets the `Command` writes the command of its template, which is for the standard
input and output unless it takes the port as `${port}`. A language server which LSP4IJ starts over a socket is then
switched back to the standard input and output, and a warning says so, with an action which opens its settings; set
the socket again with a command that takes the port. A language server which runs already, and to which LSP4IJ
attaches, keeps its socket, since LSP4IJ doesn't use its command. So does a language server whose template lists only
socket modes in its [`transports`](./UserDefinedLanguageServerTemplate.md#transports), since it can't talk over its
standard input and output: with an `Auto` port, a warning says that its command needs `${port}`, with the same action.

A [template](./UserDefinedLanguageServerTemplate.md#template-descriptor) sets the transport in its
[`socket`](./UserDefinedLanguageServerTemplate.md#socket), and lists the transports which its language server supports
in [`transports`](./UserDefinedLanguageServerTemplate.md#transports).

LSP4IJ listens on the loopback addresses only, `127.0.0.1` and `::1`. The output of a language server which LSP4IJ starts is shown in the
`Server Log` tab of the [LSP console](./UserGuide.md#lsp-console), since the socket carries the protocol: its standard output as
information, and its standard error as errors. As with any TCP transport
of LSP, which has no handshake to authenticate its peer, any local process can connect to a loopback port: on a machine
shared with other users, prefer the standard input and output.

A language server which LSP4IJ starts may listen on, or connect to, either loopback address, `127.0.0.1` or `::1`, as
one which uses `localhost` may get either: LSP4IJ connects to both, and listens on both.

### Mappings tab

The `Mappings tab` provides the capability to `associate the language server with the proper files` identified by: 

 * [IntelliJ  Language](https://plugins.jetbrains.com/docs/intellij/custom-language-support.html) 
 * [IntelliJ File type](https://www.jetbrains.com/help/idea/creating-and-registering-file-types.html) 
 * `File name pattern`

Here are mappings samples with the [typescript-language-server](https://github.com/typescript-language-server/typescript-language-server):

 * The existing `JavaScript` file type is used to associate the file to the language server: 

![TypeScript file type](images/user-defined-ls/typescript-language-server/TypeScriptServerDialog_FileType.png)

* Since IntelliJ (Community) doesn't provide file type by default `TypeScript`, the file name patterns of the
  template are used too, for the TypeScript and React files:

![TypeScript file name patterns](images/user-defined-ls/typescript-language-server/TypeScriptServerDialog_FileNamePatterns.png)

NOTE: it is better to use file name pattern instead of creating custom file type for TypeScript, since by default 
IntelliJ Community support `TypeScript syntax coloration` with `TextMate`. If you define a file type, you will
lose syntax coloration.

#### Language ID

When you declare mapping, you can fill the `Language ID` column which is used to declare the LSP [TextDocumentItem#languageId](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocumentItem)
to identify the document on the server side.

For instance the [vscode-css-languageservice](https://github.com/microsoft/vscode-css-languageservice) (used by the vscode CSS language server) expects the `languageId` to be `css` or `less`.
To do that, set `css` in the `Language ID` column of the mapping of the CSS files, and `less` in that of the LESS files,
as the `CSS Language Server` template does with the `languageId` of its mappings.

### Configuration tab

The `Configuration tab` allows to configure the language server with the expected (generally JSON format) configuration. 

Here are configuration sample with the [typescript-language-server](https://github.com/typescript-language-server/typescript-language-server):

![Configuration with TypeScript](images/user-defined-ls/typescript-language-server/TypeScriptServerDialog_Configuration.png)

A property set to `null` in `Configuration` or `Initialization Options` reaches the language server as `null`, so that
it can reset that setting to its default.

Once the language server is created, its settings page also has a `Configuration` for this project, which is merged over the `Configuration` of all projects, see
[Configuration of a project](./UserGuide.md#configuration-of-a-project). A user-defined language server has an id of
its own in each IDE, so the shared settings of the project store too the id of its template and its name, which find
the language server of another member of the team, or the one which you create again once you removed it, if exactly
one matches: see [Configuration of a project](./UserGuide.md#configuration-of-a-project).

LSP4IJ must be able to read the JSON fields: `Configuration`, `Initialization Options` and `Experimental` in the
`Server` tab of the `Configuration` tab, the configuration in its `Client` tab, and the JSON of the `Installer` and
`Workspace Folders` tabs. It reads them leniently, so comments (`//`, `/* */` and `#`), unquoted names and
single-quoted strings are accepted, but a missing brace or a trailing comma is not. `Configuration`,
`Initialization Options` and `Experimental` must stay readable once their macros, such as `$PROJECT_DIR$`, are
expanded, which a Windows path in a string may not. A language server with a field that can't be read is not saved:
the `New Language Server` dialog lists the errors and disables `OK`, and the settings page shows the error.

### Debug tab

The `Debug tab` is available when you have created the language server definition. It allows to customize the 
level Trace used in LSP console. It has no debug port: to debug the language server, add its debug options to its
command in the `Server` tab.

### Installer tab

The `Installer tab` provides the capability to declare with JSON, the language server installation
with task to execute like:

 * `exec` to execute a command (ex: `npm install typescript-language-server` to install the [typescript-language-server](https://github.com/typescript-language-server/typescript-language-server)).
 * `download` to download the language server from a given url according the OS and the architecture.
 * `showMessage` to show a notification, as when a tool which the installation needs is missing.

![Installer tab](images/user-defined-ls/InstallUserDefinedLanguageServer.png)

A language server created with this JSON runs it at its first start, see
[When the installer runs](./Installer.md#when-the-installer-runs). `Install if Needed` and `Reinstall`, in the context
menu of the language server on the settings page, run it once it is applied, and its output shows
in the `LSP Trace` tab of the LSP console. See [here](./Installer.md)
to understand how to write this JSON installer descriptor.

### Workspace Folders tab

[Workspace folders](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspaceFolder) define the scope of files that the language server will analyze. They can be sent to the language server:

 * At startup via the [initialize](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#initialize) request
 * Dynamically via [workspace/didChangeWorkspaceFolders](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didChangeWorkspaceFolders) notifications

This tab allows you to configure and preview how workspace folders will be discovered and sent to your language server.

#### Configuration strategies

##### Root type

The `rootType` defines which IntelliJ project structure to use as workspace folders:

 * `PROJECT_BASE` (default): Uses [content roots](https://www.jetbrains.com/help/idea/content-roots.html#adding_content_root)
 * `SOURCE_ROOTS`: Uses [source roots](https://www.jetbrains.com/help/idea/content-roots.html#folder-categories)  
 * `NONE`: No workspace folders

```json
{
    "rootType": "SOURCE_ROOTS"
}
```

This configuration will populate `InitializeParams.workspaceFolders` when the language server starts:

```json
{
  "workspaceFolders": [
    {
      "name": "my-module",
      "uri": "file:///path/to/my-module"
    }
  ]
}
```

##### Marker-based discovery

If `rootType` strategies don't match your project structure, use markers to define workspace folders based on specific files. This is useful for:

- Mono-repos with multiple independent modules
- Python projects with `pyproject.toml` or `setup.py`
- Projects where workspace boundaries are defined by configuration files

```json
{
  "markers": [
    "pyproject.toml",
    "pom.xml",
    ".git"
  ]
}
```

When a file is opened, LSP4IJ walks up the directory tree to find the closest marker file and uses its directory as the workspace folder.

**Note:** Marker-based discovery always uses [lazy mode](#lazy-mode).

#### Lazy mode

By default (eager mode), all workspace folders are sent at startup via the `initialize` request. For large projects, this can cause the language server to load and analyze many files unnecessarily.

**Lazy mode** defers workspace folder discovery: folders are sent progressively via `workspace/didChangeWorkspaceFolders` notifications as you open files.

```json
{
    "rootType": "PROJECT_BASE",
    "lazy": true
}
```

**Example:** Consider a project with 2 [content roots](https://www.jetbrains.com/help/idea/content-roots.html#adding_content_root): `client` and `common`.

![Project content roots](./images/workspace-folders/ProjectContentRoots.png)

**Eager mode** (`lazy: false`):
- All folders sent at startup in the `initialize` request:
  ```json
  {
    "workspaceFolders": [
      { "uri": "file:///.../client", "name": "client" },
      { "uri": "file:///.../common", "name": "common" }
    ]
  }
  ```
- Language server loads **all** files from both `client` and `common`, even if you only open a file in `common`

You can see this behavior with the following configuration:

![Root type - PROJECT_BASE](./images/workspace-folders/RootType_PROJECT_BASE.png)

**Lazy mode** (`lazy: true`):
- Empty workspace folders at startup:
  ```json
  {
    "workspaceFolders": []
  }
  ```
- When you open a file from `common`, only that folder is sent via `workspace/didChangeWorkspaceFolders`:
  ```json
  {
    "event": {
      "added": [{ "uri": "file:///.../common", "name": "common" }],
      "removed": []
    }
  }
  ```

#### Several language server instances

By default, one language server instance serves all workspace folders of a project. If parts of a project need a server process of their own, for example because each one has its own environment, `serverInstances` says which instance serves a file. It takes `rootType` or `markers`, as described above:

```json
{
    "serverInstances": {
        "markers": ["pyproject.toml"]
    }
}
```

Files with the same root share an instance:

 * An instance starts when the first of its files is opened. The Language Servers view shows it as a process of its own, with the path of its root in the project. Its node stays when the instance stops or is replaced, with its traces and logs, for the next instance of that root.
 * It's initialized with its root as `rootUri`.
 * A file without a root gets no instance, so this language server provides no features for it. LSP4IJ says so once, when such a file is open in an editor.
 * With markers, the search stops at the project: a file without a marker up to its topmost content root has that content root as its root, so no instance runs above the project. In a project with content roots, a file outside all of them has no root then.
 * All instances use the same command. If no working directory is configured, an instance runs in its root, and one
   whose root is in an archive in the project's directory. A configured working directory applies to every instance,
   so all of them get the environment of that one directory.
   With `${instanceRoot}` in it, as in `${instanceRoot}/server`, each instance runs in a directory of its own root,
   with the environment of that directory.
 * Stop on an instance in the Language Servers view, or too many failed starts of it, switch off that instance only, and the others keep working. Restart switches it on again, and so does a changed configuration.
 * Each instance needs a connection of its own. Over a socket, use an automatic port, and let LSP4IJ start the language server: the settings don't save `serverInstances` with a language server that runs already, or with a fixed port.
 * The [installer](#installer-tab) is one for all instances: it checks and installs the language server once.

Without `rootType` and `markers` next to `serverInstances`, the root is the only workspace folder of an instance. With them, they describe the workspace folders inside an instance:

```json
{
    "serverInstances": {
        "markers": ["pyproject.toml"]
    },
    "rootType": "SOURCE_ROOTS"
}
```

Here, each folder with a `pyproject.toml` has an instance, and that instance gets the source roots inside it. With `"lazy": true`, it gets them through `workspace/didChangeWorkspaceFolders` as their files are opened. A workspace folder reaches the instance that its own directory has as root: a folder of another instance doesn't, nor does a folder above the root, such as one that contains several instances. An instance that would start without a folder gets its root, unless `rootType` next to `serverInstances` is `NONE`. In lazy mode, an instance starts without folders and gets those of its files as they are opened, and a file outside all of them adds none.

In this example, `backend` and `frontend` each contain a `pyproject.toml` and source roots, so each has its own instance. `scripts/tool.py` has no marker up to the project's folder, so that folder is its root, with an instance of its own:

![Several language server instances](./images/workspace-folders/ServerInstances.png)

Changing this configuration, the command, the working directory, the environment variables or the mappings replaces the instances. Those with an open file start again, the others when one of their files is opened.

#### Testing your configuration

The **preview panel** on the right shows how workspace folders will be sent based on your configuration.

**Checkbox unchecked** - Shows all discovered workspace folders (discovery mode):

![Root type - PROJECT_BASE - lazy](./images/workspace-folders/RootType_PROJECT_BASE_lazy.png)

**Checkbox checked** - Shows only folders sent at initialization (empty in lazy mode):

![Root type - PROJECT_BASE - lazy](./images/workspace-folders/RootType_PROJECT_BASE_lazy_checkInit_empty.png)

**Drag & drop or click "Open file..."** to simulate opening a file and see which workspace folder it belongs to:

![Root type - PROJECT_BASE - lazy](./images/workspace-folders/RootType_PROJECT_BASE_lazy_checkInit_openFile.png)

With `serverInstances`, the preview shows each language server instance with its workspace folders below it, so a file you open shows which instance serves it.

If a file is not included in any workspace folder, it will appear under a "(No root)" node:

![Root type - PROJECT_BASE - lazy](./images/workspace-folders/RootType_PROJECT_BASE_noRoot.png)

## Language servers of the project

A project can share language servers with everybody who uses it: each one is a folder of `.lsp4ij/lsp` in the project,
with the files of a [template](#custom-template-structure), which you commit with the project. In this project, a
language server of the project replaces the language server of the IDE with the same id.

`This project` of [Store in](#new-language-server-dialog) creates one. LSP4IJ starts the language servers of a project
only once the project is trusted, as they run programs: `This project` is unavailable in a project which isn't trusted.

Once the project has language servers, or a `.lsp4ij/lsp` folder, `Settings | Languages & Frameworks | Language
Servers (LSP4IJ) | Servers` lists them in the `This project (.lsp4ij/lsp)` group, and those of the IDE and of the plugins in the
`This IDE` group. A language server of the IDE which one of the project replaces says `replaced in this project`.

![Language servers of the project](./images/user-defined-ls/LanguageServersOfTheProject.png)

The page of a language server of the project says where it is stored, with a link which opens its `template.json`.
`Apply` writes its folder. Some values stay on this machine, and the page says which ones a language server has: the
values of its inputs, and a command which an installer set, which the folder couldn't take. The project doesn't share
environment variables either.

A change of the folder which the page has loaded, as the command which an installer writes, or a pull while the page
of the language server shows in the console, shows in the page where you didn't change it, and `Apply` keeps it; where
you did, `Apply` tells you that the folder changed, and the next `Apply` writes your change over it. A pull, or another
tool, which changes the folder while the settings show loads only once you close them: until then, the page doesn't
show the change, and `Apply` tells you that the folder changed. To keep the change, close the settings and open them
again, which shows it, before you make your edits; `Apply` again writes all the values of the page over the change.

The context menu of the list moves and copies language servers, which keep their id, so that their settings and run
configurations still find them:

 * `Copy to Project` stores a copy of a language server of the IDE in the project: the other projects keep the one of
   the IDE.
 * `Move to Project` stores it in the project, and removes it from the IDE: the other projects no longer have it.
 * `Move to IDE` stores a language server of the project in the settings of the IDE, and removes its folder from the
   project.

In IntelliJ 2026.2 and later, the tooltip of each action says what it does, or why it is disabled (since LSP4IJ
0.31.2).

The environment variables and the values of the inputs go along on this machine, as the folder doesn't have them.

A command which starts with a path of this machine may not work for the others: see [The path of the
program](#the-path-of-the-program).

`Delete Server` of a language server of the project deletes its folder, which the local history keeps, for everybody who
uses the project once the change is committed.

When the project isn't trusted, the list says how many language servers of the project wait for its trust, with a link
which trusts it. They load as soon as you trust the project there, or in the banner of the IDE. Once
`Trusted Locations` in the settings of the IDE have the project, that link loads them without a question.

Once the project is trusted, LSP4IJ asks nothing more: the language servers which a pull brings, or the new command of
one, start as the folder has them, as a trusted project runs the build scripts which a pull brings with Gradle or Maven.
Review the changes of `.lsp4ij` in a pull as you review those of the build.

What the project shares is what the folders of `.lsp4ij/lsp` have: the name, the icon, the URL of its page, the command, with one
for each OS where the template has them, the working directory, the transport, the mappings, the configuration, its JSON
Schema, the initialization options, the experimental client capabilities, the client configuration, the workspace folder
settings, the installer, the template which the language server was created from, and its base: the values of the
template when the language server took them, in the `base/` folder of its folder, against which a [template
update](./UserGuide.md#template-updates) merges. The command and the working directory have the paths of your home and
of the project as `$USER_HOME$` and `$PROJECT_DIR$`, which each machine reads as its own. The values of the inputs, a
command which an installer set and which the folder couldn't take, the environment variables, and the debug and trace
preferences stay on each machine. The settings page of a language server of the project edits its environment variables,
and says which of these values it has. LSP4IJ keeps the values of the inputs, the environment variables, and the command
and the installed state of the installer in the workspace file of the project, `.idea/workspace.xml`, which isn't
committed. So they come back when the project opens again, and when a checkout brings back a folder that another branch
didn't have. `Delete Server` forgets them.

A pull which adds, changes or removes a folder of `.lsp4ij/lsp` loads once the IDE sees the change: a new language
server starts for the open files which it serves, a removed one stops, and a changed one takes its new values in place,
as when you apply them in its settings. It starts again in the same cases, as for a new command, and gets a new
configuration through `workspace/didChangeConfiguration`.

The editor completes the keys of a `template.json` in `.lsp4ij/lsp`, shows what each is, and marks a wrong value, as an
unknown `mode` of a `socket`, with the [JSON Schema](../src/main/resources/jsonSchema/languageServerTemplate.schema.json)
of its [fields](./UserDefinedLanguageServerTemplate.md#fields). A key which LSP4IJ doesn't know has a weak warning,
such as `Unknown key 'programArg': this version of LSP4IJ ignores it`: it is misspelt, or for a later version. Since
LSP4IJ 0.31.3.

### Template updates of the language servers of the project

A language server of the project created from a template is offered the [updates of its
template](./UserGuide.md#template-updates) in its project, after each load of `.lsp4ij`: as the project opens, and once
a pull changed the folder, rather than once per start of the IDE. Its notification says where the project shares it, as
the update changes the files there, which everybody who uses the project gets once you commit them:

* `Apply` and `Show changes` write the values and the new base, in `base/`, in one change of the folder, which the undo
  and the local history keep.
* `Ignore this version` writes the version into the `ignoredTemplateVersion` of its `template.json`: the whole team
  ignores it once you commit it.

Commit the change, and your teammates aren't told of the update after their pull: their language server has the base
of the template then. Its notification of a load before the pull expires, and its `Apply` and `Show changes` save
nothing if the user clicks them before it does. A teammate who runs an earlier LSP4IJ, whose template is older than the
base, isn't told either: an update never takes a language server back to an older template. A version of a later
template which a teammate ignored stays ignored after your update. The next loads don't tell again of a language server
while its notification is there.

`Apply` and `Show changes` take the files of the folder as they begin. If a file of the folder has unsaved changes, or
the folder changed since, as by a pull which loaded while a merge window showed, or one which the IDE hasn't loaded
yet, nothing is written: a notification says why, and the notification of the update stays, to try again once you saved
the file, or once the pull loaded. If a write fails part of the way and can't put back a file which it changed, the
notification says that the update was only partly written: check the folder, or revert it, before you try again.

A mapping which this IDE can't resolve, as one of a language which a teammate's plugin has, stays in the folder for the
teammates who have it, and an update doesn't change it here: a change of the template to the mappings compares and
merges the ones which this IDE resolves.

### The path of the program

A command which starts with a path of this machine, such as `/opt/homebrew/bin/lua-language-server`, doesn't work for a
teammate who has the program in another folder. When `Copy to Project`, `Move to Project` or the `New Language Server`
dialog stores such a command in the project, and the `PATH` finds the same program by its name, LSP4IJ asks which one
the project shares (since LSP4IJ 0.31.3):

![Share the name of the program](./images/user-defined-ls/ShareNameOfProgram.png)

 * `Use lua-language-server` stores the name. It works on each machine whose `PATH` has the program.
 * `Keep Path` stores the path.

A path in your home or in the project has `$USER_HOME$` or `$PROJECT_DIR$` instead, without a question.

## Using template
Template can be used to quickly create user defined language server pre-filled 
with server name, command, mappings and potential configurations.

When a language server has the name of the template already, as when a template exported from it is imported again,
the new one gets the name with a number, as `CSS Language Server (2)`.

#### Default template
The `Choose template...` link, next to `Template` in the New Language Server dialog, lists the default language server
templates (located in the `templates/lsp` directory of the classpath), pre-filled with server name, command, mappings
and potential configuration. Each row shows the languages of a template, the name of its server, as `Metals`, and its id,
sorted by the languages, so that the two C# language servers stand together, and its tooltip has the name of the
template, a description, and a table of its languages, its files, and whether LSP4IJ installs the language server or
only finds the one you install. Typing searches, as the
bottom of the popup says: the search finds a template by its languages, the name of its server, its name, its id, or the
languages, file types and file name patterns of its mappings: `swift` finds `SourceKit-LSP`, and `python` finds
`basedpyright`. The search shows first the templates whose first language is what you typed, then those which have it
among their languages, then those of whose languages it finds a part, then those whose server, name or id it finds, and
last those which it finds only by their mappings. A row whose columns don't show what the search matched shows it after
the id: the name of the template, as that of OmniSharp for `css`, else a file name pattern, as `harper-ls  *.swift`,
else a file type or a language, shortened with `…` if the popup is too narrow for it. The tooltip highlights what the
search matched too, and shows the files which it matched first. Enter chooses the first one.

![New Language Server with Default Template](./images/user-defined-ls/NewLanguageServerWithDefaultTemplate.png)

* [Ada Language Server](./user-defined-ls/ada-language-server.md)
* [Angular Language Server](./user-defined-ls/angular-language-server.md)
* [Astro Language Server](./user-defined-ls/astro-ls.md)
* [basedpyright](./user-defined-ls/basedpyright.md), for Python and the Python cells of Jupyter notebooks
* [Biome](./user-defined-ls/biome.md), for JavaScript, TypeScript, JSON, CSS, HTML and more
* [C# Language Server (OmniSharp)](./user-defined-ls/omnisharp-roslyn.md)
* [C# Language Server (Roslyn)](./user-defined-ls/roslyn-language-server.md)
* [CSS Language Server](./user-defined-ls/vscode-css-language-server.md)
* [Camel Language Server](./user-defined-ls/camel-lsp-server.md)
* [Candor Language Server](./user-defined-ls/candor-lsp.md)
* [Clangd](./user-defined-ls/clangd.md) 
* [Clojure LSP](./user-defined-ls/clojure-lsp.md)
* [Cpp Language Server](./user-defined-ls/cpp-ls.md)
* [Dart LSP server](./user-defined-ls/dart-lsp.md) 
* [Docker Language Server](./user-defined-ls/docker-language-server.md)
* [Ecstasy Language Server](./user-defined-ls/xtc-lsp.md)
* [ESLint Language Server](./user-defined-ls/vscode-eslint-language-server.md) 
* [Erlang Language Platform (ELP)](./user-defined-ls/erlang-elp.md)
* [Erlang Language Server (erlang_ls, discontinued October 2024)](./user-defined-ls/erlang-ls.md)
* [Expert](./user-defined-ls/expert.md), for Elixir
* [Go Language Server](./user-defined-ls/gopls.md)
* [Godot Language Server](./user-defined-ls/godot.md)
* [Harper Language Server](./user-defined-ls/harper-ls.md)
* [JQ Language Server](./user-defined-ls/jq-lsp.md)
* [Julia Language Server](./user-defined-ls/julia.md)
* [LSP Server for EOLANG](./user-defined-ls/eo-lsp-server.md) 
* [Lua Language Server (LuaLS)](./user-defined-ls/lua-language-server.md)
* [Luau Language Server](./user-defined-ls/luau-lsp.md)
* [Perl Language Server](./user-defined-ls/perl-lsp.md)
* [PHP Language Server (php-lsp)](./user-defined-ls/php-lsp.md)
* [R Language Server](./user-defined-ls/r-languageserver.md)
* [Ruby LSP](./user-defined-ls/ruby-lsp.md)
* [Rust Intelligence](./user-defined-ls/rust-intelligence.md)
* [Rust Language Server](./user-defined-ls/rust-analyzer.md) 
* [Scala Language Server (Metals)](./user-defined-ls/metals.md)
* [Smart Data Lake Language Server](./user-defined-ls/sdl-lsp.md)
* [SourceKit-LSP](./user-defined-ls/sourcekit-lsp.md)
* [Stylelint Language Server](./user-defined-ls/stylelint-lsp.md)
* [Svelte Language Server](./user-defined-ls/svelte-language-server.md) 
* [SysML v2 Language Server](./user-defined-ls/sysml-lsp.md)
* [Tailwind CSS Language Server](./user-defined-ls/tailwindcss-language-server.md)
* [Terraform Language Server](./user-defined-ls/terraform-ls.md)
* [Tinymist](./user-defined-ls/tinymist.md)
* [TypeScript Language Server](./user-defined-ls/typescript-language-server.md)
* [Vue.js Language Server](./user-defined-ls/vue-js-language-server.md)
* [WGSL Analyzer](./user-defined-ls/wgsl-analyzer.md)
* [Zig Language Server (ZLS)](./user-defined-ls/zls.md)

The `Server` tab links the page of the template, its [`url`](./UserDefinedLanguageServerTemplate.md#fields), as
`Read the instructions`. That page holds the instructions of a default template, which has no `README.md`.

#### Custom template

The `Import template...` link, next to `Choose template...`, or `Import...` in `Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers`,
can be used to select an extracted directory (containing `template.json`) to load a custom language server template.
They open IntelliJ's file chooser, the same on every operating system, as for a debug adapter, rather than the native
dialog of macOS and Windows.
These templates can be pre-filled with server name, command, mappings and potential configuration.

The selected directory contents should match the [custom template structure](#custom-template-structure).
If the template directory contains a `README.md` file, you can open the instructions by pressing the help icon: the
dialog shows that button only for a template with a `README.md`.

Custom templates can be created by [exporting templates](#exporting-templates).

![New Language Server with Custom Template](./images/user-defined-ls/NewLanguageServerWithCustomTemplate.png)

### Exporting templates

Users can export their own language servers to a zip file, where each language server is a separate directory. 
This can be done from `Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers` (`Export Server` / `Export Servers` or `Export All`,
once pending edits are applied).
The save dialog starts in the folder of the project, and suggests a name with the date of the export, as
`lsp4ij-export-2026-12-17.zip`. It is IntelliJ's save dialog, the same on every operating system, rather than the
native dialog of macOS and Windows.

Extract the exported `.zip` archive and select an individual server directory containing `template.json` as a template for a new language server by [importing a custom template](#custom-template).

The `template.json` of an exported language server has its `name`, its command as the `default` of `programArgs`, its
working directory as `workingDir` when one is set, and its mappings. It has no `id` and no environment variables. The
`template.json` of a language server with [inputs](./UserDefinedLanguageServerTemplate.md#inputs) has its `inputs`,
what each is, but not their values, which are yours, as paths on your machine: an import of it asks for them again. The
`template.json` of a language server which talks over a socket has its
[`socket`](./UserDefinedLanguageServerTemplate.md#socket): the `mode`, the `port` (0 for `Auto`), and the `host` when
one is set. The `template.json` of a language server created from a bundled template also has the
[`transports`](./UserDefinedLanguageServerTemplate.md#transports) of that template, which the settings of the language
server apply too. A language server created from the TypeScript template, for instance, exports `transports` with only
`stdio`, so the New Language Server dialog shows the same hint for an import of it, and the same warning when Socket is
chosen. Export finds the template by its `id` among the bundled templates, as the settings do: a language server
without a template, created from a [custom template](#custom-template), or whose template LSP4IJ no longer bundles,
exports no `transports`. A language server which talks over a socket, from a template whose `transports` list only
`stdio`, exports both, so an import of it also warns that the socket mode of the template isn't one of its transports.
The New Language Server dialog gives the language server that it creates from an import the `workingDir` of the
template.

#### Custom template structure
An exported directory contains the following files, but only `template.json` is required.
- `template.json`
- `settings.json`
- `settings.schema.json`
- `initializationOptions.json`
- `experimental.json`
- `clientSettings.json`
- `installer.json`
- `workspaceFolderSettings.json`
- `icon.svg`, for a language server with an [icon](#server-tab)

An empty field is exported as `{}`.

A `README.md` file can be added manually to each of the language server directories to provide instructions 
for the corresponding language server.

See [here](./UserDefinedLanguageServerTemplate.md) for more information about those JSON structures.
