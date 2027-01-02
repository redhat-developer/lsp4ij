# User-defined language server template

LSP4IJ provides a [default user-defined language server template](./UserDefinedLanguageServer.md#default-template),
stored in the [templates folder](https://github.com/redhat-developer/lsp4ij/tree/main/src/main/resources/templates).

This section explains how to structure a user-defined template for your language server. A template is a folder with
these files, of which only `template.json` is required. LSP4IJ ignores any other file in the folder.

* [`template.json`](#template-descriptor): describes the language server, the command that starts it and its file
  mappings.
* `settings.json`: the `Configuration` of the `Server` tab of the `Configuration` tab, which LSP4IJ sends to the
  language server. `{}` without the file.
* `settings.schema.json`: the JSON Schema of `settings.json`, which the `Configuration` field uses.
* `initializationOptions.json`: the `Initialization Options`, which LSP4IJ sends in the `initialize` request. `{}`
  without the file.
* `experimental.json`: the `Experimental` field, the `experimental` client capabilities of the `initialize` request.
  `{}` without the file.
* `clientSettings.json`: the configuration of the `Client` tab of the `Configuration` tab, which sets how LSP4IJ
  itself handles the language server. `{}` without the file.
* [`installer.json`](./Installer.md): defines how to check, install, and configure the server.
* `workspaceFolderSettings.json`: the JSON of the
  [`Workspace Folders` tab](./UserDefinedLanguageServer.md#workspace-folders-tab). LSP4IJ reads it with the template,
  and the New Language Server dialog gives it to the language server that it creates.
* `icon.svg` (optional): the icon of the language server, an SVG image of at most 256 KB, which LSP4IJ shows in the size
  of an icon. A template imported from a folder can have an `icon.png` instead, which LSP4IJ stores as an `icon.svg`. An
  image which can't be shown gives the default icon. Since LSP4IJ 0.31.3.
* `README.md` (optional): the instructions of a template imported from a folder, which the help button of the New
  Language Server dialog shows. The dialog shows that button only for a template with a `README.md`. A bundled template
  has none: its instructions are its page under `docs/user-defined-ls`, which the dialog links as
  `Read the instructions`, see [`url`](#fields).

## How to Contribute a User-Defined Language Server Template

If you have [created a user-defined language server](./UserDefinedLanguageServer.md#new-language-server-dialog) 
and want to share it with others, you can contribute it to the official template repository used by LSP4IJ. Follow the steps below to submit your contribution.

### Steps to Contribute

1. **Edit the `template.json`**  
   After [exporting](./UserDefinedLanguageServer.md#exporting-templates) your language server, a folder will be generated containing `template.json`.
  - Add a unique `id` to identify your language server.
  - Add its `language`, a `description`, and its `type` when the `id` isn't the name of its server, which the
    `Choose template...` popup shows (see [Fields](#fields)).
  - Adjust the `programArgs` section to support all relevant operating systems.
  - See the [template descriptor](#template-descriptor) section for more details.

2. **Submit a Pull Request**  
   Add your language server template folder in the [`/templates/lsp`](https://github.com/redhat-developer/lsp4ij/tree/main/src/main/resources/templates/lsp) directory.
  - Follow the structure of existing examples like [`/templates/lsp/typescript-language-server`](https://github.com/redhat-developer/lsp4ij/tree/main/src/main/resources/templates/lsp/typescript-language-server).

3. **Write the Documentation**  
   Provide documentation for your language server in the [`/docs/user-defined-ls`](https://github.com/redhat-developer/lsp4ij/tree/main/docs/user-defined-ls) folder.
  - Use existing docs as reference, for instance: [`/docs/user-defined-ls/typescript-language-server`](https://github.com/redhat-developer/lsp4ij/tree/main/docs/user-defined-ls/typescript-language-server.md).
  - Name the page after the `id` of the template, or set the [`url`](#fields) of `template.json` to it: the
    `Read the instructions` link of the New Language Server dialog opens it.
  - This page is the only place of the instructions of a bundled template: if your template folder has a `README.md`,
    move its content to the page, and leave the `README.md` out of the template folder.

4. **Reference it**  
   Add your language server in the [`Default template`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServer.md#default-template).

### ✅ Contribution Checklist

- [ ] `template.json` contains a unique `id` and correct `programArgs`
- [ ] `template.json` has a `language` and a `description`, and a `type` when the `id` isn't the name of its server
- [ ] Template is placed under `/templates/lsp/<your-language-server-name>`
- [ ] Documentation is placed under `/docs/user-defined-ls/<your-language-server-name>.md`, named after the `id` of the template or set as its `url`
- [ ] The template folder has no `README.md`: its instructions are its documentation page only
- [ ] Template is listed in the [Default template](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServer.md#default-template)
- [ ] `./gradlew updateTemplateVersions` was run, which gave the template its `lastChanged` and its hash (see [Changing a template](#changing-a-template))
- [ ] Pull Request includes only relevant files and follows the structure of existing examples

### Changing a template

A user-defined language server or debug adapter copies the values of its template once. When a later LSP4IJ changes
them, LSP4IJ tells the user, and offers to take the changes (see [Template updates](./UserGuide.md#template-updates)).
The values are those which a server takes from its template: the mappings, the configuration and its JSON Schema, the
initialization options, the client configuration and the installer of a language server, and the mappings, the debug
configurations and the installer of a debug adapter. The command, the name and the other fields aren't.

The build keeps a hash of these values of each bundled template in
[`src/test/resources/templates/template-hashes.properties`](https://github.com/redhat-developer/lsp4ij/tree/main/src/test/resources/templates/template-hashes.properties),
and a test fails when they change, with a message which names the template. After a change of a template, or a new one,
run:

```bash
./gradlew updateTemplateVersions
```

It sets the [`lastChanged`](#fields) of each template whose values changed to the version of LSP4IJ which is being
built, as `0.31.2`, and writes their new hashes: commit both. `lastChanged` is the release of the last change which the
users of the template should get: those of a server created from an earlier release of the template are told of the
update once they install that release. For a change which they needn't be told of, write the hashes only, and
`lastChanged` stays as it is:

```bash
./gradlew updateTemplateVersions -PtemplateChangeNotifies=false
```

Such a change is a fixed typo in a description of the configuration, a file which is only formatted anew, as the hash
of a file is that of its text, or an installer which installs into the same folder in another way. Each bundled
template started with `lastChanged` `0.31.0`, as LSP4IJ 0.31.0 was the first release whose servers stored their
template: a server created by 0.31.0 or earlier is told only of a change in a later release.
 
## Template descriptor

The template descriptor (`template.json`) is a JSON file used to define:

* the server ID and name
* the command to start the server
* the inputs of the command, which the user or the installer fills in (optional)
* the socket of a language server which doesn't talk LSP over its standard input and output (optional)
* the transports which the language server supports (optional)
* the file type mappings

All its fields are listed in [Fields](#fields).

#### Example `template.json`

```json
{
  "id": "typescript-language-server",
  "name": "TypeScript Language Server",
  "programArgs": {
    "default": "typescript-language-server --stdio",
    "windows": "typescript-language-server.cmd --stdio"
  },
  "transports": [
    {
      "mode": "stdio",
      "argument": "--stdio"
    }
  ],
  "fileTypeMappings": [
    {
      "fileType": {
        "name": "JavaScript",
        "patterns": ["*.js"]
      },
      "languageId": "javascript"
    },
    {
      "fileType": {
        "name": "JavaScript-React",
        "patterns": ["*.jsx"]
      },
      "languageId": "javascriptreact"
    },
    {
      "fileType": {
        "name": "TypeScript",
        "patterns": ["*.ts"]
      },
      "languageId": "typescript"
    },
    {
      "fileType": {
        "name": "TypeScript-React",
        "patterns": ["*.tsx"]
      },
      "languageId": "typescriptreact"
    }
  ]
}
```

This language server talks LSP over its standard input and output only, so the template lists `stdio` in its
`transports` and has no `socket`. See [Socket](#socket) for a template with one.

#### Fields

| Field                 | Value                                                                                                                                                                                                                                                                  | Default                                                                                                        |
|-----------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------|
| `id`                  | the id of the template. A language server created from the template keeps it: the banner which suggests the template for a file it supports stays away while such a language server exists, and the settings and the [export](./UserDefinedLanguageServer.md#exporting-templates) of the language server take the `transports` of the bundled template with this id. | none                                                                                                           |
| `name`                | the name of the language server                                                                                                                                                                                                                                        | none                                                                                                           |
| `language`            | the languages of the template, as `"C, C++, Objective-C"`, which the first column of the `Choose template...` popup shows, by which the popup sorts the templates, and which its search finds. It is only shown: the files of the language server are those of its mappings | none: the popup shows the `name` and the `id`, and sorts the template by its `name`                            |
| `type`                | the name of the server of the template, as `"Metals"` for the Scala language server, which the second column of the `Choose template...` popup shows, and which its search finds. Leave it out when the `id` is that name, as `gopls`                                  | none                                                                                                           |
| `description`         | one sentence about the language server, which the tooltip of its row in the `Choose template...` popup shows, with its `name`, its `language`, its files and whether it has an installer                                                                                                          | none                                                                                                           |
| `url`                 | the page of the instructions, which the `Server` tab links as `Read the instructions`                                                                                                                                                                                  | `https://github.com/redhat-developer/lsp4ij/tree/main/docs/user-defined-ls/<id>.md`                            |
| `dev`                 | `true` lists the template only when the IDE runs with `idea.plugin.in.sandbox.mode`, as `runIde` does                                                                                                                                                                  | `false`                                                                                                        |
| `programArgs`         | the command which starts the language server, by OS, see [Command](#command). Required.                                                                                                                                                                                | none                                                                                                           |
| `inputs`              | the values which the command takes as `${input:id}`, which the user or the installer fills in, see [Inputs](#inputs)                                                                                                                                                   | none                                                                                                           |
| `workingDir`          | the working directory, which the New Language Server dialog gives the language server it creates. An [exported](./UserDefinedLanguageServer.md#exporting-templates) language server writes it.                                                                         | none: the language server runs in the project's directory, or in the root of each instance                    |
| `env`                 | the environment variables of the `Server` tab: `variables`, an object of names and values, and `includeSystemEnvironmentVariables`, `true` to pass the IDE's environment variables too                                                                                 | without `env`, no variables, and the IDE's are passed; `includeSystemEnvironmentVariables` is `false` when `env` doesn't set it |
| `fileTypeMappings`    | the files of the language server: each entry has a `fileType`, with the `name` of an IntelliJ file type, file name `patterns`, or both, and the `languageId` of the files                                                                                              | none                                                                                                           |
| `languageMappings`    | the files of the language server by IntelliJ language: each entry has the `language`, an IntelliJ language id, and the `languageId` of the files                                                                                                                       | none                                                                                                           |
| `socket`              | how LSP4IJ talks to a language server over a TCP socket, see [Socket](#socket)                                                                                                                                                                                         | the standard input and output, or the first mode of `transports` when it lists only socket modes               |
| `transports`          | the transports which the language server supports, see [Transports](#transports)                                                                                                                                                                                       | none                                                                                                           |
| `expandConfiguration` | `true` checks `Expand JSON when configuration is sent to the server`: a name with dots in the `Configuration`, as `"css.validate": true`, is sent as nested objects, `{"css": {"validate": true}}`                                                                      | `false`                                                                                                        |
| `disablePromotionFor` | plugin ids: while one of these plugins is installed, the banner which suggests the template for a file it supports doesn't show, as the Clojure LSP template does for `com.github.clojure-lsp`                                                                         | none                                                                                                           |
| `promotable`          | `false`: the banner which suggests templates for a file never suggests this one, as for the discontinued erlang-ls. The New Language Server dialog still lists it. LSP4IJ 0.30.1 and earlier don't know the field, and still suggest it                                 | `true`                                                                                                         |
| `minLsp4ijVersion`    | the earliest version of LSP4IJ which reads the template, as `"0.31.0"`: an earlier LSP4IJ, from 0.30.3 on, neither imports it nor creates a language server from it. See [A minimum version of LSP4IJ](./Installer.md#a-minimum-version-of-lsp4ij)                     | none: every version reads the template                                                                         |
| `lastChanged`         | the release of LSP4IJ of the last change of the values which a language server takes from the template, and which its users should get, as `"0.31.1"`: a language server created from an earlier release of the template is told of the update (see [Template updates](./UserGuide.md#template-updates)). `./gradlew updateTemplateVersions` sets it, see [Changing a template](#changing-a-template) | none: a hash of these values tells that the template changed, but not in which release                         |

A `fileType` with both a `name` and `patterns` gives two mappings, one for the file type and one for the patterns,
with the same `languageId`. The banner shows only in a file which IntelliJ opens as plain text, with TextMate, or with a
file type of your own from the `File Types` settings, and which no language server maps: one of yours, from a template
or not, or one of a plugin, also while it is disabled. A Jupyter notebook (`.ipynb`) is the exception, both ways:

* the banner never shows in a notebook which an IDE without notebook support opens as text: a language server would get
  the JSON of the notebook as a text document;
* it does show in a notebook which the IDE opens with its notebook support, as PyCharm does, whose cells LSP4IJ
  synchronizes, and suggests the templates which map `*.ipynb`. A language server created from that banner maps only
  the notebooks: the template's other mappings, as the Python files of basedpyright, which the IDE supports itself,
  are left out, and can be added in the `Mappings` tab. Since LSP4IJ 0.31.1.

`Dismiss` in the banner hides the templates which it suggests, and only them: the banner of a file of another language
still suggests its templates. *Settings | Languages & Frameworks | Language Servers (LSP4IJ) | Servers*, tab *Configuration*, lists
the dismissed templates under `Dismissed suggestions`, and `Suggest them again` makes the banner suggest them again, once
applied. An LSP4IJ before 0.31.0 turned the banner off for every template with `Dismiss`, which nothing turned on again:
0.31.0 shows it again.

#### Command

`programArgs` holds the command by OS. LSP4IJ takes the value of the OS it runs on, `windows`, `mac` or `unix` (Linux
and other Unix systems), and `default` when there is none for it. The New Language Server dialog puts it in the
`Command` field.

LSP4IJ starts the command without a shell: it expands the macros, such as `$USER_HOME$`, and then splits the command at
its spaces. A part in double quotes stays one argument, so put a path in quotes, as the CSS template does, for a home
directory with a space:

```json
{
  "programArgs": {
    "default": "node \"$USER_HOME$/.lsp4ij/lsp/vscode-langservers-extracted/node_modules/vscode-langservers-extracted/lib/css-language-server/node/cssServerMain.js\" --stdio"
  }
}
```

The split has no other rule, so a command can't express everything that a shell can:

* There is no escape: a `"` can't be part of an argument, also not as `\"`. `foo "a\"b"` gives `foo` and `a\b`, and
  `sh -c "node \"/a b/x.js\""` doesn't give `sh` the command `node "/a b/x.js"`.
* Single quotes are kept as they are, and don't keep spaces: `node '/a b/x.js'` gives `node`, `'/a` and `b/x.js'`.
* An argument loses the spaces at its start and end, and an empty one, as `""`, is left out: `foo --prefix ""` gives
  `foo` and `--prefix`.

The `command` of an installer's [`exec`](./Installer.md#task-exec) task can also be an array of its arguments, which
has none of these limits.

Don't start the command with `sh -c` or `cmd /c` unless it needs shell syntax, see
[Environment variables](./UserDefinedLanguageServer.md#environment-variables). The command can also take the
placeholders `${instanceRoot}` and `${port}`, see [Macro syntax](./UserDefinedLanguageServer.md#macro-syntax), and the
[inputs](#inputs) of the template, as `${input:id}`.

#### Inputs

**Since LSP4IJ 0.30.3.** A value of the command which only the user knows, as the path of a file of their project, or
which the installer sets, as the path of the JAR that it downloaded, is an input. The template declares it once in
`inputs`, and the command takes it as `${input:id}`, as VS Code's
[input variables](https://code.visualstudio.com/docs/reference/variables-reference#_input-variables) do:

```json
{
  "programArgs": {
    "default": "java -jar \"${input:installpath}\" \"--definitions=${input:definitions}\""
  },
  "inputs": [
    { "id": "installpath", "description": "Path to the camel-lsp-server JAR", "filledBy": "installer" },
    { "id": "definitions", "description": "Path to globalTypes.d.luau", "optional": true }
  ]
}
```

| Field         | Value                                                                                                                                                                  | Default              |
|---------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------|
| `id`          | the id of the input, which the command takes as `${input:id}`. Required, and unique in the template                                                                    | none                 |
| `description` | what the input is, as the `Server` tab shows it, such as `Path to globalTypes.d.luau`. Required                                                                        | none                 |
| `optional`    | `true`: the language server starts without the input. While the input is empty, the argument which takes it is left out, as `"--definitions=${input:definitions}"`     | `false`              |
| `filledBy`    | `installer`: the [`setInput`](./Installer.md#task-setinput) task of the installer sets the input, which the user can still change                                      | the user fills it in |

The values are plain text, which can have macros, such as `$USER_HOME$`. LSP4IJ replaces each `${input:id}` with its
value when it starts the language server, before it expands the macros of the command, and then splits the command
into its arguments, as in [Command](#command):

* An argument is the text between two spaces outside double quotes. An optional input which is empty leaves out the
  whole argument which takes it, with its double quotes. Put an input whose value may have spaces, as a path, in
  double quotes, so that its value stays one argument. In `sh -c "..."`, the part in double quotes is one argument, so
  an optional input in it would leave out all of it.
* A language server whose command takes a required input which is empty, also one that the installer sets and hasn't
  set yet, isn't started: the notification and the LSP console say which input to fill in. The same for an
  `${input:id}` which the language server has no input for.

The `Server` tab shows the inputs in a table below the command, with what each is and its value, which the user
edits, and the line below the command shows the command with the values. A required input which the command takes is
an error while it is empty, `Fill in: <description>`: the New Language Server dialog keeps `OK` disabled, and the
settings refuse `Apply`. An input which the installer sets may stay empty there: the installer fills it in when it
runs, at the first start of the language server.

What LSP4IJ can't use in `inputs` is shown as a warning in the New Language Server dialog, which says what LSP4IJ does
instead: an input without an `id`, which is ignored, an `id` that an input before it has, a missing `description`, for
which the id is shown, a `filledBy` other than `installer`, which leaves the input to the user, and an `${input:id}` in
`programArgs` which the template doesn't declare.

LSP4IJ 0.30.2 and earlier don't know `inputs`, and give the language server `${input:id}` as it is: a template with
inputs needs `"minLsp4ijVersion": "0.30.3"`, see [A minimum version of LSP4IJ](./Installer.md#a-minimum-version-of-lsp4ij).
The template of the [Luau Language Server](./user-defined-ls/luau-lsp.md) has two optional inputs, for its type
definitions and its documentation.

#### Socket

`socket` is optional: without it, LSP4IJ talks to the language server over its standard input and output, unless its
[`transports`](#transports) lists only socket modes. A language server which talks LSP over a TCP socket instead has a
`socket`, whose `mode` is one of the [transports](./UserDefinedLanguageServer.md#transport):

* `attach`: LSP4IJ attaches to a language server which runs already and listens on `host` (the loopback address by
  default) and `port`.
* `startAndConnect`: LSP4IJ starts the language server, which listens on the port, and connects to it.
* `startAndAccept`: LSP4IJ listens on the port and starts the language server, which connects to it.

| Field  | Value                                                                          | Default                                         |
|--------|--------------------------------------------------------------------------------|-------------------------------------------------|
| `mode` | `attach`, `startAndConnect`, `startAndAccept`, or `stdio`                      | none: standard input and output, with a warning |
| `host` | a plain host name or IP address, used by `attach` only                         | the loopback address                            |
| `port` | a number from 0 to 65535; 0 lets LSP4IJ choose a free port (not with `attach`) | 0                                               |

A `mode` of `stdio` is the same as no `socket`. The command of a language server which LSP4IJ starts takes the port as
`${port}`, and a `port` of 0, or none, lets LSP4IJ choose a free one. With `attach`, LSP4IJ can't choose the port, so
the New Language Server dialog asks for one. A value LSP4IJ can't use, such as a missing or unknown `mode` or a `port`
that isn't a number from 0 to 65535, is shown as a warning in the New Language Server dialog, which says what LSP4IJ
does instead:

```json
{
  "id": "my-language-server",
  "name": "My Language Server",
  "programArgs": {
    "default": "node path/to/server.js --socket=${port}"
  },
  "socket": {
    "mode": "startAndAccept",
    "port": 0
  }
}
```

#### Transports

`transports` is optional. A template can list the transports which its language server supports, in `transports`,
each with its `mode` (`stdio` or one of the socket modes above) and the `argument` of the
command for it. The New Language Server dialog then helps with the transport: for a language server which lists only
`stdio`, a hint says that it talks LSP only over its standard input and output, for one which lists only socket modes, a
hint says that it talks LSP only over a socket, and for each socket mode which it lists, a hint below the socket modes
names the mode and the argument. Every transport can still be chosen, as the template may be the starting point of a
language server of your own which does talk over a socket: Socket, for a language server which lists only `stdio`,
gives the warning "The template says this language server talks LSP only over its standard input and output", which
blocks neither OK nor Apply in the settings of a language server created from the template.
Without `transports`, no hint shows.

A language server which lists only socket modes is the other way round: `Standard input and output (stdio)` gives the
warning "The template says this language server talks LSP only over a socket", which blocks neither OK nor Apply
either. Without a `socket`, the New Language Server dialog selects `Socket` for it, in the first mode of the list, with
an `Auto` port, or, for `attach`, no port yet. An [installer](./UserDefinedLanguageServer.md#transport) whose command
has no `${port}` leaves it on its socket, rather than switching it to its standard input and output, where it couldn't
talk at all; with an `Auto` port, a warning then says that its command needs `${port}`.

| Field      | Value                                                                 | Required |
|------------|-----------------------------------------------------------------------|----------|
| `mode`     | `stdio`, `attach`, `startAndConnect` or `startAndAccept`              | yes      |
| `argument` | the argument of the command for this mode, such as `--socket=${port}` | no       |

An entry with a missing or unknown `mode` is skipped, and shown as a warning in the New Language Server dialog. Without
an `argument`, the hint names only the mode. The hints follow the order of the list, and Socket starts in the first
socket mode of the list. The CSS language server, for instance, is started over its standard input and output, and also
talks over a socket it connects to:

```json
{
  "id": "vscode-css-language-server",
  "programArgs": {
    "default": "node .../cssServerMain.js --stdio"
  },
  "transports": [
    {
      "mode": "stdio",
      "argument": "--stdio"
    },
    {
      "mode": "startAndAccept",
      "argument": "--socket=${port}"
    }
  ]
}
```

When the user changes the transport, in the New Language Server dialog or in the settings of a language server created
from the template, the argument of the chosen transport replaces that of another listed transport in the command. The
arguments are matched as whole words, and the one which comes last in the command is replaced. A command with none of
the listed arguments stays as it is, and so does the command when LSP4IJ loads a template or saved settings. The
settings, and the installer of a language server created from the template, find the template by its `id` among the
bundled templates, so a language server created from a
[custom template](./UserDefinedLanguageServer.md#custom-template) gets this in the New Language Server dialog only.
The [export](./UserDefinedLanguageServer.md#exporting-templates) of a language server finds its template in the same
way, and writes the `transports` of the template: the New Language Server dialog gives an import of the export the
same hints, warning and arguments as the template. The export of a language server created from a custom template has
no `transports`.

#### Socket and transports

`socket` and `transports` answer two questions. `socket` is the transport which the New Language Server dialog
preselects, and which an [exported](./UserDefinedLanguageServer.md#exporting-templates) language server keeps.
`transports` lists what the language server supports: it changes what the dialog offers and hints, and the argument
that a change of the transport swaps in the command, and an exported language server has the `transports` of its
bundled template. A `socket` whose `mode` isn't one of the `transports` is still preselected, and the New Language
Server dialog warns: "The socket mode ... of the template isn't one of its transports". Keep them in line, for instance
with the `socket` mode as the socket mode of `transports`. The export of a language server which talks over a socket
that its template doesn't list, as one created from the TypeScript template, has both, and so gives this warning too
when it's imported.

## Installer descriptor

A template can have an installer, `installer.json`, which checks that its language server or debug adapter is
installed, installs it when it isn't, as with `npm install` or a download from GitHub, and can then set the command
that starts it. LSP4IJ runs it at the first start of a language server created from the template, before the first
debug session of a debug adapter, and when the user installs or reinstalls the server. Its format is described in
[Installer descriptor](./Installer.md).

The sections about the installer that this page had are on that page now:

* <a id="unique-url"></a>The `url` of a `download` task: [Unique URL](./Installer.md#unique-url).
* <a id="github-asset-download"></a>The `github` of a `download` task: [GitHub asset download](./Installer.md#github-asset-download).
* <a id="output-customization"></a>The `output` of a `download` task: [Output customization](./Installer.md#output-customization).
