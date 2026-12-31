# Developer Guide

DAP support provides a [generic DAP configuration interface](./UserGuide.md) that allows to configure any DAP server. 
The fact that it is generic can confuse the user with all the possible configurations.

To improve the user experience, it is possible to register a custom DAP server via the
`com.redhat.devtools.lsp4ij.debugAdapterServer` extension point which allows for example:

* to [embed the DAP server in its plugin](#embed-the-dap-server) to avoid the user to download it, to configure its environment.
* to [customize the DAP server startup](#customize-the-dap-server-startup) to avoid the user to configure it.
* to [customize the Run/Debug configuration interface](#provide-your-own-rundebug-configuration) to simplify and provide a user interface adapted to the language.
* to [manage its own type of breakpoints](#manage-your-own-type-of-breakpoints) to avoid being polluted by the breakpoints of other DAP servers.
* to [customize how variables and expressions are shown](#customize-variables-and-expressions).

Since LSP4IJ 0.31.2, the API that this guide describes is stable: `DebugAdapterDescriptorFactory` and
`DefaultDebugAdapterDescriptor` are no longer `@ApiStatus.Experimental`, and LSP4IJ keeps the API compatible. What is
still experimental is marked `@ApiStatus.Experimental` itself:
`DebugAdapterDescriptor#createDisassemblyBreakpointHandler`, and `DAPClient#isSupportsClipboardContext`, which is new
in 0.31.2. The members that only LSP4IJ calls are
`@ApiStatus.Internal`. The trace of a factory, `getServerTrace()` and `setServerTrace(ServerTrace)` of
`DebugAdapterDescriptorFactory`, is deprecated for removal: the trace of a debug session is the one of its run
configuration, which `DebugAdapterDescriptor#getServerTrace()` gives. Since 0.31.2 too,
`DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATIONS` can't be changed.

* [Before you start](#before-you-start)
* [How a debug session starts](#how-a-debug-session-starts)
* [TypeScript DAP server](#typescript-dap-server), a step-by-step example
* [Starting the DAP server](#starting-the-dap-server)
* [Launch and attach](#launch-and-attach)
* [Provide your own Run/Debug configuration](#provide-your-own-rundebug-configuration)
* [Manage your own type of breakpoints](#manage-your-own-type-of-breakpoints)
* [Customize variables and expressions](#customize-variables-and-expressions)
* [Customize the DAP client](#customize-the-dap-client)
* [Screenshots of the documentation](#screenshots-of-the-documentation)

# Before you start

Declare the dependency on LSP4IJ in your `plugin.xml`, and exclude LSP4J from your plugin's dependencies, as for a
language server: see [Reference LSP4IJ](../DeveloperGuide.md#reference-lsp4ij). The DAP classes of LSP4J
(`org.eclipse.lsp4j.debug`) come from LSP4IJ too.

The main classes are:

| Class | Role |
|-------|------|
| `debugAdapterServer` extension point | Registers a DAP server: its id, its name and its factory. |
| `DebugAdapterDescriptorFactory` | One instance per DAP server. It says which files the server debugs, which breakpoint types and executors it supports, and creates a descriptor for each debug session. |
| `DebugAdapterDescriptor` | One instance per debug session. It starts the DAP server, gives the `launch` or `attach` arguments, says when the client can connect, and creates the breakpoint handlers, the DAP client and the variable support. |
| `DAPRunConfigurationBase` | The base class of a DAP Run/Debug configuration. LSP4IJ's runner runs any configuration of this class. |

# How a debug session starts

When the user runs or debugs a DAP Run/Debug configuration:

1. The configuration asks the factory of its DAP server for a descriptor
   (`DebugAdapterDescriptorFactory#createDebugAdapterDescriptor`).
2. The descriptor starts the process of the session with `startServer(DebugMode)`, in the mode that `getDebugMode()`
   returns. For a launch it calls `startServer()`, which starts the DAP server. For an attach it starts nothing
   by default (see [Launch and attach](#launch-and-attach)).
3. `getServerReadyConfig(DebugMode)` says when the DAP server is ready, and so when the client connects to it
   (see [Wait for the DAP server](#wait-for-the-dap-server)).
4. The client connects with a socket if it knows a port, and through the standard input and output of the process
   otherwise (see [Transport](#transport)).
5. The client sends `initialize`, with the arguments of `createInitializeRequestArguments`, and then `launch` or
   `attach` with the parameters of `getDapParameters()`. A launch also gets `noDebug`, which is `true` when the
   user runs the configuration rather than debugs it. When the server sends the `initialized` event, the client sends
   the breakpoints, when it debugs, and `configurationDone`, when the server supports it.

# TypeScript DAP server

In this example we will explain how to register [VSCode JS Debug DAP server](./user-defined-dap/vscode-js-debug.md) 
with the `com.redhat.devtools.lsp4ij.debugAdapterServer` extension point.

## Embed the DAP server

Here we will embed the [VSCode JS Debug DAP server](./user-defined-dap/vscode-js-debug.md) in your plugin.
You will need to download the `js-debug-dap-v*.tar.gz` asset from the [VSCode JS Debug releases](https://github.com/microsoft/vscode-js-debug/releases)
and extract it. It contains a `js-debug` folder.

The DAP server is started as a separate process (`node`), which cannot read a file inside your plugin's jar. So ship the
`js-debug` folder in your plugin's directory, next to its `lib` folder, and not in `src/main/resources`. With the
[IntelliJ Platform Gradle Plugin](https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html),
copy it from your project into the sandbox, which `buildPlugin` packs into the plugin's distribution:

```kotlin
tasks {
    prepareSandbox {
        from(layout.projectDirectory.dir("js-debug")) {
            into(pluginName.map { "$it/js-debug" })
        }
    }
}
```

![Embed VSCode JS Debug](images/developer-guide/DAP_server_embed.png)

At runtime, your plugin's directory is the plugin path of your plugin's descriptor, which your plugin's class loader
(a `com.intellij.ide.plugins.cl.PluginAwareClassLoader`) gives:

```java
Path dapServerPath = ((PluginAwareClassLoader) TypeScriptDebugAdapterDescriptor.class.getClassLoader())
        .getPluginDescriptor()
        .getPluginPath()
        .resolve("js-debug/src/dapDebugServer.js");
```

## Customize the DAP server startup

Configuring manually [VSCode JS Debug DAP server](./user-defined-dap/vscode-js-debug.md) can be boring:

 * you need to download `js-debug-dap-v*.tar.gz` and unzip it, unless the installer of the template does it, and
   update the path of the DAP server in the command of the debug adapter, in the settings, if you put it elsewhere than
   `$USER_HOME$/.lsp4ij/dap/vscode-js-debug`.
 * the UI configuration is little complex.

![DAP generic interface server](./images/developer-guide/DAP_generic_interface_server.png)

In this step we will register the DAP server with the `com.redhat.devtools.lsp4ij.debugAdapterServer` extension point.

### DebugAdapterDescriptor

Create the `TypeScriptDebugAdapterDescriptor` class like this:

```java
package my.dap.server;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.ide.plugins.cl.PluginAwareClassLoader;
import com.intellij.openapi.fileTypes.FileType;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.WorkingDirectoryConfigurable;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.ServerReadyConfig;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Map;

public class TypeScriptDebugAdapterDescriptor extends DebugAdapterDescriptor {

    private static final Path dapServerPath = ((PluginAwareClassLoader) TypeScriptDebugAdapterDescriptor.class.getClassLoader())
            .getPluginDescriptor()
            .getPluginPath()
            .resolve("js-debug/src/dapDebugServer.js");

    public TypeScriptDebugAdapterDescriptor(@NotNull RunConfigurationOptions options,
                                            @NotNull ExecutionEnvironment environment,
                                            @Nullable DebugAdapterServerDefinition serverDefinition) {
        super(options, environment, serverDefinition);
    }

    @Override
    public ProcessHandler startServer() throws ExecutionException {
        String command = "node \"" + dapServerPath + "\" ${port} 127.0.0.1";
        GeneralCommandLine commandLine = createStartServerCommandLine(command);
        return startServer(commandLine);
    }

    @Override
    public @NotNull Map<String, Object> getDapParameters() {
        // language=JSON
        String launchJson = """                
                {
                  "type": "pwa-node",
                  "name": "Launch TypeScript file",
                  "request": "launch",
                  "program": "${file}",
                  "cwd": "${workspaceFolder}",
                  "outFiles": [
                    "${workspaceFolder}/**/*.(m|c|)js",
                    "!**/node_modules/**"
                  ],
                  "sourceMaps": true,
                  "__workspaceFolder": "${workspaceFolder}"
                }
                """;
        String file = ((FileOptionConfigurable) options).getFile();
        String workspaceFolder = LaunchUtils.getWorkspaceFolder(((WorkingDirectoryConfigurable) options).getWorkingDirectory(),
                environment.getProject());
        LaunchUtils.LaunchContext context = new LaunchUtils.LaunchContext(file, workspaceFolder);
        return LaunchUtils.getDapParameters(launchJson, context);
    }

    @Override
    public @NotNull ServerReadyConfig getServerReadyConfig(@NotNull DebugMode debugMode) {
        return new ServerReadyConfig("Debug server listening at ");
    }

    @Override
    public @Nullable FileType getFileType() {
        return null;
    }
}
```

* `startServer()` starts the DAP server. `${port}` in the command is replaced with a free port, and the client
  connects to the server on that port (see [Starting the DAP server](#starting-the-dap-server)).
* `getDapParameters()` returns the arguments of the `launch` request. `LaunchUtils.getDapParameters` replaces
  `${file}` and `${workspaceFolder}` in the JSON with the values of the `LaunchContext`. Here they come from the
  options of the generic DAP Run/Debug configuration, which implement `FileOptionConfigurable` and
  `WorkingDirectoryConfigurable`. A configuration created from a file has no working directory:
  `LaunchUtils.getWorkspaceFolder` then gives the project's directory, as the generic configuration does.
* `getServerReadyConfig(DebugMode)` makes the client wait until the server writes `Debug server listening at `
  before it connects (see [Wait for the DAP server](#wait-for-the-dap-server)).
* `getFileType()` returns the file type of the editors where the user types expressions: Evaluate, watches and
  breakpoint conditions. `null` means plain text.

### DebugAdapterDescriptorFactory

Create the `TypeScriptDebugAdapterDescriptorFactory` class like this:

```java
package my.dap.server;

import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import org.jetbrains.annotations.NotNull;

public class TypeScriptDebugAdapterDescriptorFactory extends DebugAdapterDescriptorFactory {

    @Override
    public DebugAdapterDescriptor createDebugAdapterDescriptor(@NotNull RunConfigurationOptions options,
                                                               @NotNull ExecutionEnvironment environment) {
        return new TypeScriptDebugAdapterDescriptor(options, environment, getServerDefinition());
    }
}
```

### debugAdapterServer extension point

Register the `TypeScriptDebugAdapterDescriptorFactory` class with the `debugAdapterServer` extension point like this:

```xml
<extensions defaultExtensionNs="com.redhat.devtools.lsp4ij">
    <debugAdapterServer
        id="typescript"
        name="TypeScript"
        factoryClass="my.dap.server.TypeScriptDebugAdapterDescriptorFactory" />
</extensions>
```

`id`, `name` and `factoryClass` are the ones you need. The extension point also takes a `description` element (HTML),
an `icon` (a resource path, 13x13 pixels), and `bundle`, `nameKey` and `descriptionKey` to take the name and the
description from a resource bundle.

### Declare the files that the DAP server debugs

The files that a DAP server debugs are the ones where the user can put its breakpoints, the ones that **Run** and
**Debug** in the editor's context menu run with it, and the ones whose breakpoints a debug session sends to it. Two
`isDebuggableFile` methods decide this: the factory's, for where breakpoints can be put and for the context menu, and
the descriptor's, for the breakpoints that a running session sends. By default both read the DAP server's file
mappings.

You can declare these mappings with the [file mappings](../DeveloperGuide.md#declare-file-mappings) of language
servers, whose `serverId` is the id of the DAP server:

```xml
<extensions defaultExtensionNs="com.redhat.devtools.lsp4ij">
    <fileNamePatternMapping patterns="*.ts"
                            serverId="typescript"/>
</extensions>
```

LSP4IJ's language server registry logs a warning for a mapping whose `serverId` is not a language server's. To avoid
it, or to decide in code, override `isDebuggableFile` in your factory:

```java
@Override
public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
    return "ts".equals(file.getExtension());
}
```

and in your descriptor too, for example by asking the factory. Otherwise the descriptor still reads only the
mappings, and a debug session marks the breakpoints in your files as invalid:

```java
@Override
public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
    DebugAdapterServerDefinition serverDefinition = getServerDefinition();
    return serverDefinition != null && serverDefinition.getFactory().isDebuggableFile(file, project);
}
```

**Run** and **Debug** in the editor's context menu create a generic DAP Run/Debug configuration, which the factory's
`prepareConfiguration(RunConfiguration, VirtualFile, Project)` fills with the file and the id of the DAP server. Override
it to fill it otherwise, or return `false` to create none, for example when your DAP server only attaches. When a saved
generic DAP Run/Debug configuration already runs that file, the context menu copies it instead, and does not ask the
factory.

### Test your debugAdapterServer

At this step, you can test your `TypeScriptDebugAdapterDescriptorFactory` with the generic Debug Adapter Protocol run
configuration. You should see TypeScript in its `Debug adapter`:

![DAP generic interface server](./images/developer-guide/DAP_test_step1.png)

Select it, select the TypeScript file that you wish to run in its `File` and run the configuration.
It should start your DAP server and execute the TypeScript file. The run configuration shows the DAP parameters of
LSP4IJ's default launch configuration, since the factory doesn't override `getLaunchConfigurations()`: your
descriptor's `getDapParameters()` gives those which the client sends. It also shows the hint that the debug adapter has
no predefined launch configurations, whose link is about the templates of user-defined debug adapters. To offer debug
configurations of your own in `Debug configuration:`, for each debug mode, override `getLaunchConfigurations()` in your
factory.

# Starting the DAP server

## The process

`startServer()` returns the `ProcessHandler` of the DAP server. `DebugAdapterDescriptor` helps to build it:

* `createStartServerCommandLine(command)` parses the command and replaces `${port}` with a free port, which the client
  then uses. `createStartServerCommandLine(workingDirectory, command, environmentVariables, includeSystemEnvironment)`
  sets the working directory and the environment variables of the process too. These keep the rule which came before
  the `Transport` of a user-defined debug adapter: `${port}` is a free port. The variant which also takes a
  `UserDefinedTransport` creates the command line as that transport says: over the standard input and output,
  `${port}` stays as it is, and a socket on a fixed port gives `${port}` that port, which the client connects to also
  when the command doesn't take it. The generic DAP Run/Debug configuration uses it for the command of its user-defined
  DAP server.
  `LaunchUtils.getWorkingDirectory(workingDirectory, file, project)` gives the working directory of the generic
  configuration: the one it sets, and without one the directory of its file, or the project's directory.
* `startServer(GeneralCommandLine)` starts the process. When the process ends, the console shows its exit code.

If you create the `ProcessHandler` in another way, call `DAPProcessTerminatedListener.attach(processHandler)` to
show the exit code too.

## Wait for the DAP server

The client connects when `getServerReadyConfig(DebugMode)` says that the server is ready:

| `ServerReadyConfig` | The client connects |
|---------------------|---------------------|
| `new ServerReadyConfig(int connectTimeout)` | after `connectTimeout` milliseconds; `0` connects at once. |
| `new ServerReadyConfig(String pattern)` | when the server writes a line which starts with the given text. The pattern can also give the address and the port, as in `DAP server listening at: ${address}:${port}` (see the [Go Delve example](./user-defined-dap/go-delve.md)); an IPv6 address is written in brackets, as `[::1]:12345`. A server which writes lines, none of them such a line, and then nothing for 30 seconds, didn't start: the session says so, with the pattern and the last lines which the server wrote, and ends its process. A server which writes nothing, or goes on writing, is waited for as long as it takes. |
| `new ServerReadyConfig(String address, int port)` | to the given address and port: for an attach at once, and for a launch when a socket to the port opens. |

By default, `getServerReadyConfig` returns the address and the port of an attach configuration (see
[Launch and attach](#launch-and-attach)). For the generic DAP Run/Debug configuration, it follows the wait which the
configuration has of its own, and otherwise the one of its user-defined DAP server: with the DAP server of a plugin and
no wait of its own, the client connects at once. For the options of other configurations, it waits 500 milliseconds.

## Transport

The client connects with a socket when it knows a port: the port of `${port}`, the port of the `ServerReadyConfig`,
or the port that the pattern found in the server's output. Otherwise it reads and writes the DAP messages through the
standard output and input of the process that `startServer()` returned. The debug console then doesn't show that
standard output, from the moment the client reads it: it carries the DAP messages only. The standard error of the
process still shows.

With a socket, the client tries each address of the host of the `ServerReadyConfig`, or of the address that the
pattern found, in turn. Without an address, it tries both loopback addresses, `127.0.0.1` and then `::1`, so that it
reaches a DAP server which listens on `localhost`, whichever of the two the server got. So does the wait for a socket to
the port to open.

A DAP server that is not a separate process, for example one that runs in your language server, can return its own
`ProcessHandler`, with `new ServerReadyConfig(0)` and no port. The client reads the server's messages from the
handler's standard output (`notifyTextAvailable` with `ProcessOutputTypes.STDOUT`), and writes its own to the
handler's `getProcessInput()`.

## Install the DAP server

A factory whose `createServerInstaller()` returns a `ServerInstaller` lets LSP4IJ install the DAP server before a debug
session needs it: the runner checks the installation first and shows its progress in the console. LSP4IJ asks the
factory for the installer once, so once the installer reports the DAP server installed, the next debug sessions start
at once. See [Language server installer](../LSPApi.md#language-server-installer) for how to write an installer, and
[Install language server](../DeveloperGuide.md#install-language-server) for how it runs.

Since LSP4IJ 0.30.2, the runner gives an installer which extends `DebugAdapterServerInstallerBase` the project of the
Run/Debug configuration with `setProject(project)` before it checks the installation, and `getProject()` returns it:
the `exec` tasks of a `DeclarativeDebugAdapterServerInstaller` without a `workingDir` then run in the directory of that
project. The installer keeps the project weakly, so it doesn't keep a closed project.

# Launch and attach

`getDebugMode()` says whether the client sends `launch` or `attach`. It returns `DebugMode.LAUNCH` by default. An attach
which starts no DAP server also sends `launch` when `getDapParameters()` has `"request": "launch"`, for a DAP server
which runs already and starts the program itself (since LSP4IJ 0.31.3).

For an attach, the DAP server already runs, and the descriptor starts no process: `startServer(DebugMode.ATTACH)`
returns a process that does nothing. The client connects at once to the address and the port of
`getServerReadyConfig(DebugMode.ATTACH)`. When the options of the Run/Debug configuration implement
`AttachConfigurable`, the default `getServerReadyConfig` takes them from its address and port fields.

A descriptor whose DAP server is reached through the process that `startServer()` starts, such as one that carries its
sessions over another connection, overrides `startServer(DebugMode)` to start that process for an attach too:

```java
@Override
public ProcessHandler startServer(@NotNull DebugMode debugMode) throws ExecutionException {
    return startServer();
}
```

# Provide your own Run/Debug configuration

The generic Debug Adapter Protocol configuration shows every option of every DAP server. Your own configuration type
shows only what your users need.

LSP4IJ's runner runs any configuration that extends `DAPRunConfigurationBase`. Its `getState` asks the factory of the
configuration's DAP server for a descriptor, so the descriptor reads its options from the configuration.

## An attach configuration

LSP4IJ provides `DAPAttachRunConfiguration`, `DAPAttachRunConfigurationOptions` and `DAPAttachSettingsEditor` for a
configuration that attaches to a running DAP server, with an address, a port and the DAP server trace:

```java
public class MyAttachRunConfiguration extends DAPAttachRunConfiguration<MyAttachRunConfigurationOptions> {

    protected MyAttachRunConfiguration(@NotNull Project project,
                                       @Nullable ConfigurationFactory factory,
                                       @Nullable String name) {
        super(project, factory, name, "my-dap-server"); // the id of the debugAdapterServer
    }
}
```

```java
public class MyAttachRunConfigurationOptions extends DAPAttachRunConfigurationOptions {
}
```

Its configuration factory creates it and declares its options class:

```java
public class MyConfigurationFactory extends ConfigurationFactory {

    public MyConfigurationFactory(@NotNull ConfigurationType type) {
        super(type);
    }

    @Override
    public @NotNull String getId() {
        return getType().getId();
    }

    @Override
    public @NotNull RunConfiguration createTemplateConfiguration(@NotNull Project project) {
        return new MyAttachRunConfiguration(project, this, "My Attach");
    }

    @Override
    public @Nullable Class<? extends BaseState> getOptionsClass() {
        return MyAttachRunConfigurationOptions.class;
    }
}
```

Register its [configuration type](https://plugins.jetbrains.com/docs/intellij/run-configurations.html) as any other:

```xml
<extensions defaultExtensionNs="com.intellij">
    <configurationType implementation="my.dap.server.MyConfigurationType"/>
</extensions>
```

Its descriptor returns `DebugMode.ATTACH` from `getDebugMode()`, and the arguments of the `attach` request from
`getDapParameters()`. With `"request": "launch"` in them, LSP4IJ sends `launch` instead (see
[Launch and attach](#launch-and-attach)). It does not call its `startServer()` for an attach.

The Qute debugger of [Quarkus Tools](https://github.com/redhat-developer/intellij-quarkus/tree/main/src/main/java/com/redhat/devtools/intellij/qute/run)
is a complete example: its `QuteRunConfiguration` extends `DAPAttachRunConfiguration`.

## A launch configuration

For a launch, extend `DAPRunConfigurationBase<T>` with options that extend `DAPRunConfigurationOptionsBase`:

* `getDebugAdapterServer()` returns the server of the configuration:
  `DebugAdapterManager.getInstance().getDebugAdapterServerById("my-dap-server")`.
* The options store what your descriptor needs. Implement `FileOptionConfigurable`, `WorkingDirectoryConfigurable`
  or `EnvironmentVariablesDataConfigurable` where they fit: a descriptor that reads its options through these
  interfaces, as `TypeScriptDebugAdapterDescriptor` does, works with the generic configuration and with yours.
* `getConfigurationEditor()` returns your `SettingsEditor`. By default it returns the factory's
  `getConfigurationEditor(Project)`, which is `DAPSettingsEditor` unless the factory overrides it (see
  [The editor of a run configuration](#the-editor-of-a-run-configuration)).

## The editor of a run configuration

Since LSP4IJ 0.31.1, the editor of a generic DAP Run/Debug configuration (`DAPRunConfiguration`) is the platform's
fragmented editor, `DAPFragmentedSettingsEditor`, as the Application and Gradle run configurations have: a short form
with the debug adapter, the debug mode, the debug configuration and the command, and the working directory, the file,
the DAP parameters and the trace under `Modify options` (see the
[user guide](./UserGuide.md#dap-configuration-type)). It stores a configuration as `DAPSettingsEditor` stores it.

`DAPRunConfiguration.getConfigurationEditor()` chooses the editor from the factory of the configuration's DAP server:

* A factory which doesn't override `DebugAdapterDescriptorFactory.getConfigurationEditor(Project)`, and a
  configuration without a DAP server, get the fragmented editor. The configuration finds out from the class which
  declares that method, the factory's own class or one between it and `DebugAdapterDescriptorFactory`.
* A factory which overrides it keeps the editor which it returns, its own `SettingsEditor`, or `DAPSettingsEditor`.
  The method keeps its signature, and its default still returns `DAPSettingsEditor`, for a configuration of your own
  which extends `DAPRunConfigurationBase`: its `getConfigurationEditor()` still returns the factory's.

`DAPSettingsEditor` is deprecated since 0.31.1: it keeps its class and its constructor, and edits the configuration
on one page, as before. A factory which overrides `getConfigurationEditor(Project)` only to return it gets the
fragmented editor once it no longer overrides it. The fragmented editor needs the configuration, which
`getConfigurationEditor(Project)` doesn't get, so the factory can't return it; it is internal
(`@ApiStatus.Internal`). A configuration of your own which extends `DAPRunConfigurationBase`, and not
`DAPRunConfiguration`, can use neither `DAPSettingsEditor` nor the fragmented editor, which both edit a
`DAPRunConfiguration`: it gives an editor of its own, from its `getConfigurationEditor()` or from the
`getConfigurationEditor(Project)` of its factory.

The method `getConfigurationEditor(Project)` itself isn't deprecated: only its default, `DAPSettingsEditor`, is.

## The generic DAP Run/Debug configuration

Since LSP4IJ 0.31.0, a generic DAP Run/Debug configuration (`DAPRunConfiguration`) refers to its DAP server by its id,
`getServerId()`, and to the debug configuration of its debug mode by its id, `getDebugConfigurationId()`, instead of
copying the DAP server: the user edits the DAP server in the settings, and the changes reach every configuration which
uses it (see the [user guide](./UserGuide.md#dap-configuration-type)). For a plugin which creates, fills or reads such
configurations, as a preset of its own, or a subclass of `DAPRunConfiguration`:

* The options are the same, with the same names, so `readExternal` reads what an earlier LSP4IJ wrote. `writeExternal`
  writes only what the configuration stores: its references, the settings of its debug session, its own values, the
  last known name of its DAP server and the id of the template which it was created from (`lastKnownServerName` and
  `serverTemplateId`), which aren't own values, and the option `referenceFormat`, which says that it refers to its DAP
  server. An earlier LSP4IJ ignores these three options. It never writes the values of the DAP server which the getters
  below return. A configuration read without `referenceFormat`, as an earlier LSP4IJ or a plugin wrote it, is a copy
  of its DAP server: it runs with its own wait also when it has none, and its own mappings add to those of the DAP
  server, until it is converted. Without environment variables of its own, it gets those of its DAP server, which
  `Debug` from a file in an earlier LSP4IJ didn't copy.
* The getters of what belongs to the DAP server return the configuration's own value, if it has one, and otherwise the
  current value of its DAP server: `getCommand`, `getDebugServerWaitStrategy`, `getConnectTimeout`,
  `getDebugServerReadyPattern`, `getServerMappings`, `getServerName` and `getServerUrl`, of `DAPRunConfiguration` and of
  `DAPRunConfigurationOptions`, `getEnvData` of `DAPRunConfiguration`, and `getCommandLine` of
  `DAPRunConfigurationOptions`. Only a user-defined DAP server gives them all: with the DAP server of a plugin, only the
  mappings and the name come from it, and the command, the URL and the environment variables are empty, and the wait is
  `TIMEOUT` with no timeout. They give what a run uses. LSP4IJ 0.31.0 to 0.31.2 deprecated them, and 0.31.3 no longer
  does, as nothing replaces them (#2989). The DAP server alone, without what the configuration overrides, is what
  `getDebugAdapterServer()` of `DAPRunConfigurationOptions` returns: the one of `getServerId()`, and in another IDE,
  where a user-defined DAP server has another id, or in this IDE once it was removed, the one which stands in for it,
  as for a shared configuration (see [Shared run configurations](./UserGuide.md#shared-run-configurations)).
  `getServerMappings()` returns the configuration's own mappings, which a change changes, as before, and else copies of
  those of the DAP server, in a list which can't be changed: set them with `setServerMappings`. Without mappings of the
  DAP server either, it returns the configuration's own empty list, as before.
  `getInstallerConfiguration` and `setInstallerConfiguration` are deprecated for removal: a run doesn't run the
  installer of a configuration when it starts, but the one of its DAP server. Only the `Installer` tab of a debug
  session without a user-defined DAP server shows it.
* LSP4IJ itself reads the values of a generic configuration which belong to the DAP server with internal methods, not
  with these getters: a subclass of `DAPRunConfiguration` or of `DAPRunConfigurationOptions` which overrides one of
  them, as `getServerMappings()`, no longer changes what a run uses. Set the value with its setter instead. A run, as
  the check of the configuration, still reads the command which starts the DAP server through `getCommand()` of
  `DAPRunConfigurationOptions`, the environment variables through `getEnvData()` of `DAPRunConfiguration`, and the DAP
  parameters through `getDapParameters()` of `DAPRunConfigurationOptions`, which calls its `getLaunchConfiguration()`
  or `getAttachConfiguration()`, so that an override of them in a subclass of the options, which your factory's
  `getOptionsClass()` returns, changes what it uses, as before.
* A value which a preset sets with a setter, as `setCommand` or `setServerMappings`, is the configuration's own: it
  overrides the DAP server, and the editor of the configuration says which values it overrides (see
  [Settings of its own](./UserGuide.md#settings-of-its-own)). Its own mappings replace those of a user-defined DAP
  server in its debug sessions, as for their breakpoints, but add to those of a DAP server of a plugin, as before
  0.31.0, also in a configuration which 0.31.0 creates. Setting no value refers to the DAP server's value again: a blank
  text, no mappings, `EnvironmentVariablesData.DEFAULT` for the environment variables, and `TIMEOUT`, 0 and a blank
  pattern together for the wait, with which a configuration read without `referenceFormat` waits for nothing. LSP4IJ
  itself no longer sets them: `DebugAdapterDescriptorFactory.prepareConfiguration` sets the id of the DAP server, its
  last known name and the id of its template, instead of the server name.
* Don't write back what a getter returns, as `setCommand(getCommand())`, `setServerMappings(getServerMappings())`,
  `setEnvData(getEnvData())` or `setDapParameters(getDapParameters())`: the current value of the DAP server
  would become the configuration's own value, which overrides the DAP server from then on, and which no later change of
  the DAP server reaches. A `SettingsEditor` of your own, which your factory's `getConfigurationEditor` returns for the
  generic configuration too, must write only what the user changed, as `DAPSettingsEditor` does.
* A configuration stores one debug configuration, of its debug mode, and its own DAP parameters once, as a language
  server stores one command: `getDebugConfigurationId()` and `setDebugConfigurationId(String)` of `DAPRunConfiguration`
  and of `DAPRunConfigurationOptions` give and set the id of the debug configuration of the debug mode, and
  `getDapParameters()` and `setDapParameters(String)` its DAP parameters: the configuration's own ones, if it has
  some, and otherwise those of the debug configuration which it refers to, as they are written: `${file}` and
  `${workspaceFolder}` are not filled in, the run fills them. Without a DAP server, they are those of LSP4IJ's default
  debug configurations. Set the debug mode first: `setDebugMode(DebugMode.LAUNCH)`, then
  `setDebugConfigurationId(...)` and `setDapParameters(...)`.
* They are stored under the names of their debug mode, `launchConfigurationId` and `launchConfiguration` in the
  `Launch` debug mode, `attachConfigurationId` and `attachConfiguration` in the `Attach` one, which an earlier LSP4IJ
  reads. `getLaunchConfigurationId`, `setLaunchConfigurationId`, `getLaunchConfiguration`, `setLaunchConfiguration`,
  `getAttachConfigurationId`, `setAttachConfigurationId`, `getAttachConfiguration` and `setAttachConfiguration` are
  deprecated since 0.31.0, not for removal: they read and write the stored values of their debug mode, so that a
  preset which sets the launch values of a configuration in the `Launch` debug mode works as before, in whatever order
  it calls them, also before `prepareConfiguration` of the factory sets the debug mode. In the other debug mode, a run
  doesn't use what they set: the configuration stores it as it is set, until its editor changes its debug mode or its
  DAP server, or the conversion of a configuration of an earlier LSP4IJ converts it, which drop it. There, a getter
  returns the stored value of that debug mode: an id getter the stored id, an empty string if there is none, and a
  getter of DAP parameters the configuration's own ones of that debug mode, else those of the debug configuration of
  the stored id, the first one of that debug mode without one. A run, its check and its editor read the id of the
  debug configuration of the debug mode through `getLaunchConfigurationId()` or `getAttachConfigurationId()` of
  `DAPRunConfigurationOptions`, as they read the DAP parameters through `getLaunchConfiguration()` or
  `getAttachConfiguration()`, so that an override of them in a subclass of the options still changes what they use.
  `getAttachAddress()` and `getAttachPort()` return the configuration's own address and port of an attach, if it has
  them, and otherwise those of the `Configuration` tab of its user-defined DAP server. These getters aren't deprecated,
  but they too return the DAP server's value when the configuration has none of its own, and LSP4IJ reads them with
  internal methods as well.
* `copyTo` copies the values as they are stored: the copy refers to the same DAP server and the same debug
  configurations, and has the same own values, and no others.
* `DAPSettingsEditor`, which `DebugAdapterDescriptorFactory.getConfigurationEditor` returns, keeps its class and its
  constructor, and is deprecated since 0.31.1 (see
  [The editor of a run configuration](#the-editor-of-a-run-configuration)). It edits the configuration on one page, and writes only what the configuration stores, never what the
  getters take from the DAP server, so it keeps the values which a preset sets. The constructor of
  `DebugAdapterServerPanel` which takes `showFactoryCombo` is deprecated since 0.31.0, and ignores it, and so is its
  `updateSelectedTab(String)`, which does nothing: the editor of a run configuration no longer uses this panel, which
  has no drop-down of the DAP servers any more. Its `Configuration` tab is one form for both debug modes, which shows
  the debug configuration of its debug mode: its getters and setters of a launch and of an attach configuration and of
  their ids are deprecated since 0.31.0, and apply in their debug mode only; use `getDebugMode()`,
  `getDebugConfigurationId()` and `getDapParameters()` of the panel, and their setters, instead.
* The conversion of the configurations which an earlier LSP4IJ stored with a copy of their DAP server (see
  [Run configurations of an earlier LSP4IJ](./UserGuide.md#run-configurations-of-an-earlier-lsp4ij)) converts only
  those of LSP4IJ's own type whose class is `DAPRunConfiguration` itself: the configurations of a plugin's own type, and
  the subclasses of `DAPRunConfiguration`, are left as they are, and so are the values which a preset sets over a DAP
  server of a plugin, and temporary configurations.

## A configuration with a command for each run

Some DAP servers take what they debug, as the working directory and the test to run, on their command line rather than
in the DAP parameters, so that no one DAP server of the settings fits every run. A plugin can then create a generic
DAP Run/Debug configuration without a DAP server, with a command of its own for each run, as a temporary one for a
test which the user debugs from a line marker:

```java
RunManager runManager = RunManager.getInstance(project);
RunnerAndConfigurationSettings settings = runManager.createConfiguration(
        "Debug " + testName,
        DAPConfigurationType.getInstance().getConfigurationFactories()[0]);
DAPRunConfiguration configuration = (DAPRunConfiguration) settings.getConfiguration();

// No DAP server: the run starts the configuration's own command
configuration.setServerId(null);
configuration.setCommand(commandLine);               // this run's working directory and target
configuration.setWorkingDirectory(workingDirectory);
// The files whose breakpoints a debug session sends to the DAP server
configuration.setServerMappings(List.of(
        ServerMappingSettings.createFileTypeMappingSettings(myTestFileType.getName(), null)));
// The debug mode first, then the DAP parameters of that mode
configuration.setDebugMode(DebugMode.LAUNCH);
configuration.setDapParameters("""
        {"request": "launch"}
        """);

settings.setTemporary(true);
runManager.setTemporaryConfiguration(settings);
ProgramRunnerUtil.executeConfiguration(settings, DefaultDebugExecutor.getDebugExecutorInstance());
```

A blank `serverId`, or `none`, which an earlier editor stored, means no DAP server. The run then starts the
configuration's own command, with `DefaultDebugAdapterDescriptor`. A configuration which LSP4IJ 0.31.0 or later
creates is never converted, and neither is a temporary one (see
[Run configurations of an earlier LSP4IJ](./UserGuide.md#run-configurations-of-an-earlier-lsp4ij)). Without a DAP
server, the exception breakpoints which the user chooses in a debug session belong to the configuration, so that each
new temporary one starts from the default ones.

Your plugin can also register its DAP server with the `debugAdapterServer` extension point, without a command, and
give each configuration its id with `setServerId("my-test-debugger")`, and its command for the run with `setCommand`,
which overrides the DAP server's. Its factory then decides which files the DAP server debugs, without mappings in each
configuration, and what `Debug` from a file does for them: `prepareConfiguration` returning `false` creates no
configuration, so that your line markers create them. A configuration has the exception breakpoints which the user
chose last for the DAP server, until the user changes them in one of its debug sessions, which it then keeps, and the
conversion never changes a configuration of a DAP server of a plugin.

```xml
<extensions defaultExtensionNs="com.redhat.devtools.lsp4ij">
    <debugAdapterServer id="my-test-debugger"
                        name="My Test Debugger"
                        factoryClass="my.plugin.MyTestDebugAdapterFactory"/>
</extensions>
```

```java
public class MyTestDebugAdapterFactory extends DebugAdapterDescriptorFactory {

    @Override
    public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
        // Where breakpoints can be put, and which ones a debug session sends
        return file.getFileType() == MyTestFileType.INSTANCE;
    }

    @Override
    public boolean prepareConfiguration(@NotNull RunConfiguration configuration,
                                        @NotNull VirtualFile file,
                                        @NotNull Project project) {
        // The line markers of the plugin create the configurations, not Debug from a file
        return false;
    }
}
```

## Executors

A configuration runs with an executor only when its `canRun(executorId)` is `true`, which asks the factory's
`canRun`. By default it accepts **Run** and **Debug**. Override it in your factory to accept less, such as **Debug**
only, or an executor of your own.

# Manage your own type of breakpoints

By default, the breakpoints of a DAP server are LSP4IJ's DAP breakpoints: `DebugAdapterDescriptorFactory#supportsBreakpointType`
accepts only `DAPBreakpointType`. The user can put them in every file that such a DAP server debugs, and all these
DAP servers share them.

To give your DAP server its own breakpoints:

1. Extend `DAPBreakpointTypeBase`, which puts breakpoints in the files of the DAP servers that support the type, and
   supports conditions:

    ```java
    public class MyBreakpointType extends DAPBreakpointTypeBase<XBreakpointProperties<?>> {

        public MyBreakpointType() {
            super("my-breakpoint", "My Breakpoint");
        }

        @Override
        public @Nullable XBreakpointProperties<?> createBreakpointProperties(@NotNull VirtualFile file, int line) {
            return null;
        }
    }
    ```

2. Register it:

    ```xml
    <extensions defaultExtensionNs="com.intellij">
        <xdebugger.breakpointType implementation="my.dap.server.MyBreakpointType"/>
    </extensions>
    ```

3. Make your factory support it:

    ```java
    @Override
    public boolean supportsBreakpointType(@NotNull XBreakpointType breakpointType) {
        return breakpointType.getClass() == MyBreakpointType.class;
    }
    ```

4. Make your descriptor send its breakpoints, with a handler for the type:

    ```java
    public class MyBreakpointHandler extends DAPBreakpointHandlerBase<XLineBreakpoint<XBreakpointProperties<?>>> {

        public MyBreakpointHandler(@NotNull XDebugSession session,
                                   @NotNull DebugAdapterDescriptor descriptor,
                                   @NotNull Project project) {
            super(MyBreakpointType.class, session, descriptor, project);
        }
    }
    ```

    ```java
    @Override
    public @NotNull DAPBreakpointHandlerBase<?> createBreakpointHandler(@NotNull XDebugSession session, Project project) {
        return new MyBreakpointHandler(session, this, project);
    }
    ```

While a DAP session runs, the line breakpoints of the other breakpoint types, such as a language's own, are sent to
its DAP server too when they are in a file that the server debugs (`DebugAdapterDescriptor#isDebuggableLineBreakpoint`).

Function breakpoints and data breakpoints have their own handlers, which `createFunctionBreakpointHandler` and
`createDataBreakpointHandler` create. They send their breakpoints only to a DAP server with the
`supportsFunctionBreakpoints` and `supportsDataBreakpoints` capabilities.

# Customize variables and expressions

## Variables

The descriptor's `DebugAdapterVariableSupport` decides how the Variables view shows a variable. Set your own in the
constructor of your descriptor:

```java
public MyDebugAdapterDescriptor(@NotNull RunConfigurationOptions options,
                                @NotNull ExecutionEnvironment environment,
                                @Nullable DebugAdapterServerDefinition serverDefinition) {
    super(options, environment, serverDefinition);
    setVariableSupport(new MyDebugAdapterVariableSupport());
}
```

and override what you need:

* `getIcon(Variable)` and `getValuePresentation(Variable)`: the icon and the presentation of a variable. They use
  `isStringType`, `isNumericType`, `isBooleanType`, `isObjectType`, `isArrayType`, `isXmlType` and `isErrorType`,
  which look at the variable's `type`. Override them when your DAP server names its types differently.
* `formatValue(Variable)`: the text of a value. By default it removes the quotes around a string.
* `getDebugVariablePositionProvider()`: where the editor shows the values of the variables inline. The first provider
  that places a variable wins. By default the positions of the language servers' `textDocument/inlineValue` come
  first, and then the positions that the editor's highlighter finds; keep the language servers' provider first when
  you add one.

## Expressions

* `DebugAdapterVariableSupport#getExpressionInfo` finds the expression at the caret or under the mouse, which the
  user evaluates or sees the value of. By default it is the identifier there, with the dots of a qualified name;
  override `getTextRange` and `getExpression` for your language.
* `DebugAdapterDescriptor#getFileType()` is the file type of the editors where the user types expressions, and
  `createDebuggerEditorsProvider(FileType, DAPDebugProcess)` creates their provider. Override it to give these editors
  your language's support.
* While the program runs, `Evaluate Expression` sends an `evaluate` request with the context `repl` and no `frameId`,
  the same request as a line typed in the Debug console while the program runs. If your DAP server takes such a line as
  the program's input, as one that passes the lines of the Debug console to the program's standard input does, it
  can't tell the two apart. Override `DebugAdapterDescriptor#isGlobalEvaluationEnabled()` to return `false`:
  `Evaluate Expression` is then not available while the program runs, as before LSP4IJ 0.31.0, and evaluation in a
  stopped frame and the Debug console are unchanged. Since 0.31.1.

# Customize the DAP client

* `createInitializeRequestArguments(Map)` returns the arguments of the `initialize` request: the client's id and name,
  the adapter id (the `type` of the DAP parameters), the language of the IDE (`locale`, since 0.31.3), and the client's
  capabilities, such as `supportsANSIStyling`, which tells the DAP server that the debug console shows ANSI styles. Call `super` and change its result: an override which
  creates the arguments itself must set these capabilities too.
* `createClient(...)` creates the `DAPClient` of the session. Override it with a subclass of `DAPClient` to handle
  requests or events of your own DAP server, or to send it requests that LSP4IJ does not send.

The DAP features that the client supports, and the capabilities they need, are listed in [DAP support](./DAPSupport.md).

## DAPClient requests

`DAPClient` has public methods for the requests of these features. Each returns a completed future, and sends nothing,
when the client isn't connected to the DAP server:

* `stepBack(int threadId, SteppingGranularity granularity)` and `reverseContinue(int threadId)`: Step Back and Reverse
  Continue, for a DAP server with the `supportsStepBack` capability (`isSupportsStepBack()`). When the DAP server
  refuses, the console says why, and the session stays suspended where it was.
* `locations(int locationReference)`: asks the DAP server where a location reference which it gave points to, such as
  the `valueLocationReference` of a variable. The future's value is null when the DAP server answers without a location.
* `setExpression(String expression, int frameId, String value)`: assigns a value to an expression, for a DAP server with
  the `supportsSetExpression` capability (`isSupportsSetExpression()`).
* `terminateThreads(List<Integer> threadIds)`: terminates the threads, when the DAP server has the
  `supportsTerminateThreadsRequest` capability (`isSupportsTerminateThreadsRequest()`), and sends nothing otherwise. A
  failure is shown in the console.

## Requests which name a frame or a variable

The id of a stack frame and the `variablesReference` of a value are valid only while the program stays at the stop
where the DAP server gave them: a DAP server may give them to something else at its next stop. `getExecutionEpoch()`
returns the current execution epoch, which ends whenever the program resumes or stops, and `DAPStackFrame` has the
epoch of its stop (`getExecutionEpoch()`).

A request of your subclass which names a frame id or a `variablesReference` must be sent with `sendInExecutionEpoch`,
not directly with `getDebugProtocolServer()`:

* `sendInExecutionEpoch(DAPStackFrame frame, Supplier<CompletableFuture<T>> request)` sends the request if the frame's
  epoch is still the current one, and its thread hasn't continued alone (`allThreadsContinued: false`) since. Use it for
  the references of a frame.
* `sendInExecutionEpoch(int epoch, Supplier<CompletableFuture<T>> request)` sends the request if the given epoch is
  still the current one.
* Both have a variant with a third parameter, `String endedMessage`.

The check and the sending are atomic against a request of the client which resumes the program, so the request is
written before the program resumes, or not at all. The supplier must only write the request, and the request is
written on the calling thread: call these methods off the EDT. When the references are out of date, the request isn't
sent, and the future fails with `endedMessage`, or else with a message which says that the program has run since the
value was shown.

```java
CompletableFuture<ScopesResponse> scopes = client.sendInExecutionEpoch(frame, () -> {
    var args = new ScopesArguments();
    args.setFrameId(frame.getFrameId());
    return client.getDebugProtocolServer().scopes(args);
});
```

## The context menu of the Threads tab

The `Threads` tab of a debug session shows the context menu of the `DAP.Threads.Popup` action group, which has
`Terminate Thread`. An action which you add to this group gets the selected threads, and the `DAPClient` of the DAP
session they belong to, from `ThreadsPanel.SELECTED_THREADS`:

```java
ThreadsPanel.SelectedThreads selected = e.getData(ThreadsPanel.SELECTED_THREADS);
if (selected != null) {
    DAPClient client = selected.client();
    List<Integer> threadIds = selected.threadIds();
}
```

# Screenshots of the documentation

Most screenshots of the DAP guides which show the editor of a run configuration, or the page of a debug adapter in the
`Debug Adapter Protocol` settings, are made by a test, `DAPDocScreenshotsTest`, with the debug adapters of LSP4IJ's
templates, so that they can be made again whenever the UI changes. These are the ones which its `shots()` lists:

- in `docs/dap/images`: `DAP_run_configuration.png`, `DAP_run_configuration_modify_options.png` (the popup of
  `Modify options`, which the test lays out below its link, as a test can't show the window of a popup),
  `DAP_run_configuration_new.png`,
  `DAP_run_configuration_own_parameters.png`, `DAP_run_configuration_own_values.png`,
  `DAP_run_configuration_own_values_differences.png` (what `Show differences` shows in the diff viewer, without the
  curves between the changes of both sides, which a test can't paint), `DAP_settings.png` (the
  `Debug Adapter Protocol` page with its list of debug adapters, the part of the `Settings` dialog at the right of its
  tree), `DAP_settings_project.png` (that page with the groups of a project which shares a debug adapter in
  `.lsp4ij/dap`), `DAP_new_store_in_project.png` (the `Store in` row of the `New Debug Adapter Server` dialog),
  `DAP_settings_server.png`, `DAP_settings_mappings.png`, `DAP_settings_configuration.png` and
  `DAP_settings_installer.png`;
- in `developer-guide`: `DAP_generic_interface_server.png` and `DAP_test_step1.png`;
- in the folder of each template page, `codelldb`, `go-delve`, `julia`, `swift-lldb`, `vscode-js-debug`,
  `python-debugpy` and `ruby-rdbg`: `select_new_server.png`, `select_template.png` (the `New Debug Adapter Server`
  dialog with the popup of `Choose template...`, which the test lays out at the right of its link, with the template
  of the page selected), `run_configuration.png`, `set_traces.png`,
  `server_tab.png` and the screenshot of the `Mappings` tab (`file_mappings.png` or
  `file_mappings_tab.png`);
- `python-debugpy/attach_fields_preview.png` and `attach_fields_forced.png`, the same two of `ruby-rdbg`,
  `vscode-js-debug/run_configuration_ts.png`, and `buildx-dockerfile/setup-05-file-selection.png` and
  `config-01-dap-parameters.png`;
- in `docs/images`, for the user guide of LSP4IJ: `LanguageServerPreferences.png`,
  `LanguageServerPreferencesMappings.png` and `LanguageServerPreferencesDebug.png`, the `Language Servers` page, with
  its toolbar, and the `Server`, the `Mappings` and the `Debug` tab of a language server of a template,
  `troubleshooting/LanguageServerErrorReportingSetting.png`, its `Error reporting`, which the README points at,
  `user-defined-ls/NewLanguageServerFromSettings.png`, the `+` of its toolbar,
  `user-defined-ls/LanguageServersOfTheProject.png`, the page with
  the groups of a project which shares a language server in `.lsp4ij/lsp`, `user-defined-ls/StoreInProject.png`, the
  `Store in` row of the `New Language Server` dialog, the `New Language Server` dialog with the template of a page
  chosen, in the folder of the page in `user-defined-ls`: `select_template.png` of `clojure-lsp`, `erlang-ls`, `gopls`,
  `julia`, `metals`, `rust-analyzer`, `sourcekit-lsp`, `typescript-language-server` and `vscode-css-language-server`,
  and `new_language_server_dialog.png` of `ada-language-server`, `astro-ls`, `eo-lsp-server`, `jq-lsp`, `perl-lsp`,
  `stylelint-lsp`, `terraform-ls`, `vscode-eslint-language-server` and `wgsl-analyzer`, the dialog with the popup of
  `Choose template...`, with the template of the page selected: `select_template.png` of `clangd`, `ruby-lsp` and
  `svelte-language-server`, `harper-ls/new_language_server_dialog.png` and
  `user-defined-ls/NewLanguageServerWithDefaultTemplate.png`, the dialog as it opens, without a template:
  `user-defined-ls/NewLanguageServerDialogEmpty.png` and `user-defined-ls/NewLanguageServerWithCustomTemplate.png`, and
  `lsp-support/window_showMessage.png`, the balloon of the
  notification of a `window/showMessage`, expanded, with the border and the shadow which the balloon paints around it,
  as a test can't show the window of a balloon.

The others are made by hand, and must be made again by hand when what they show changes: the types of run
configurations (`DAP_config_type.png`), the other steps of the Docker Buildx page
(`buildx-dockerfile/setup-01-create-config.png`, `setup-03-template-selection.png`, `setup-04-env-var.png` and
`setup-06-start-debug.png`), and the screenshots of debug sessions, as `codelldb/installer_tab.png` or
`DAP_trace_tab.png`.

To make the screenshots of the test, run it alone, with `--tests`, and with the environment variable
`LSP4IJ_DOC_SCREENSHOTS` set to the images directory of the DAP guides:

```bash
LSP4IJ_DOC_SCREENSHOTS="$PWD/docs/dap/images" ./gradlew test --tests com.redhat.devtools.lsp4ij.dap.configurations.DAPDocScreenshotsTest --rerun
```

It renders them as the IDE shows them with the New UI, its Dark theme and its Inter font, at twice their size, with red
rectangles around what the text points at, and writes each one over the PNG of the same name: look at those which
changed before you commit them. It must run alone, as `--tests` runs it, in a test JVM where no other test ran before:
the icons of the IDE must be set up before the application of the tests starts. Without the variable,
`./gradlew test` renders them in memory only, with the look and feel of the tests, and checks that each one renders.

To add a screenshot, add it to `shots()` in the test: the run configuration or the debug adapter which it shows, how it
is cropped, and what its rectangles point at.
