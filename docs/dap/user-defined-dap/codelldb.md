# CodeLLDB

To debug a [Rust application](#rust-application), a [C++ application](#c-application) or a [Zig application](#zig-application), you can use the [CodeLLDB](https://github.com/vadimcn/codelldb) DAP server.

# Rust Application

Let's debug the following `main.rs` Rust file:

```rust
fn main() {
  let name = "world";
  println!("Hello, {}!", name);
}
```

![Set Breakpoint](../images/codelldb/set_breakpoint.png)

You will need to install [cargo](https://doc.rust-lang.org/cargo/getting-started/installation.html), which is used to create a Rust application with `cargo init` and to build an executable with `cargo build`.  
The executable is required for debugging.

## Initialize Rust Application

```shell
cargo init
```

This command generates a Rust application with a `src/main.rs` file. Update this file with the following content:

```rust
fn main() {
  let name = "world";
  println!("Hello, {}!", name);
}
```

To debug the Rust application, you first need to build the executable that will be used by the debugger.
In the project directory, run:

```shell
cargo build
```

This will generate an executable in the `target/debug` folder.

![Target executable](../images/codelldb/generated_executable.png)

## Configure DAP server

1. Create a DAP Run/Debug configuration:

   ![DAP Configuration Type](../images/DAP_config_type.png)

2. Next to `Debug adapter`, click on `New…`, which creates a debug adapter in
   `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol`. You can also create it there, with
   `+`, and then choose it in `Debug adapter`.

   ![Create a new debug adapter](../images/DAP_run_configuration_new.png)

3. A new dialog will open to create a DAP server. Select the `CodeLLDB` template:

   ![Select Template](../images/codelldb/select_template.png)

4. After clicking the `OK` button, the run configuration uses the new debug adapter:

   ![Select New server](../images/codelldb/select_new_server.png)

The template fills the settings of the debug adapter, which `Edit…` opens. The command, in its `Server` tab, is
`"$USER_HOME$/.lsp4ij/dap/codelldb/extension/adapter/codelldb"` (`codelldb.exe` on Windows), where the installer of the
template puts CodeLLDB (see [Debugging](#debugging)):

![Server tab](../images/codelldb/server_tab.png)

To use a CodeLLDB that you installed yourself, replace `$USER_HOME$/.lsp4ij/dap/codelldb` with the folder where you
extracted the `.vsix` file of a [CodeLLDB release](https://github.com/vadimcn/codelldb/releases), and empty the
`Installer` tab of the debug adapter, so that LSP4IJ doesn't install CodeLLDB.

5. Enable DAP server traces

If you wish to show DAP request/response traces when you will debug, in the
[`DAP Trace` tab](../UserGuide.md#dap-server-traces):

![Show DAP traces](../images/DAP_trace_tab.png)

you need to add `Trace` with `Modify options` in the run configuration, and select `verbose`.

![Set verbose traces](../images/codelldb/set_traces.png)

## Configure file mappings

To allows settings breakpoints to Rust files, the debug adapter needs mappings, in its `Mappings` tab in the settings.
As you have created it from the `CodeLLDB` template, the template has filled the file mappings like this:

![File mappings](../images/codelldb/file_mappings.png)

## Configure the executable to run/debug

Since the run configuration uses the `CodeLLDB` debug adapter, it uses its `Launch Rust file` configuration:

1. `Launch` as `Debug Mode` should be selected.
2. The DAP parameters of the launch, which the run configuration shows read only, with `${file}` and
   `${workspaceFolder}` filled in, are:

```json
{
  "type": "lldb",
  "name": "Launch Rust file",
  "request": "launch",
  "program": "${file}",
  "cwd": "${workspaceFolder}"
}
```

You also need to `select the executable` in the `File` field, which `Modify options` adds:

![DAP run configuration](../images/codelldb/run_configuration.png)

## Set Breakpoint

After applying the run configuration, set breakpoints in files that match the file mappings.
For example, set a breakpoint in the `main.rs` file:

![Set Breakpoint](../images/codelldb/set_breakpoint.png)

## Debugging

You can start the run configuration in either Run or Debug mode. 

The first time you run it, [CodeLLDB](https://github.com/vadimcn/codelldb), 
the DAP server, will be downloaded and installed: the installer downloads the `codelldb-<os>-<arch>.vsix` asset of the
latest release for your OS and architecture, extracts it into `$USER_HOME$/.lsp4ij/dap/codelldb`, and sets the command
to `"$USER_HOME$/.lsp4ij/dap/codelldb/extension/adapter/codelldb"` (`codelldb.exe` on Windows):

![Debugging / Installing](../images/codelldb/server_installing.png)

If you encounter an error during installation, go to the `Installer` tab of the debug session, and run
`Run Installation` again:

![Installer](../images/codelldb/installer_tab.png)

To change the [Installer Descriptor](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md), edit the
`Installer` tab of the debug adapter in the settings (see
[Installer tab](../UserGuide.md#installer-tab)).

Once started, with `Trace` on, you should see the DAP messages in the `DAP Trace` tab:

![Debugging / DAP Trace](../images/DAP_trace_tab.png)

You will also see `Threads` and `Variables`:

![Debugging / Threads](../images/codelldb/debug_threads_tab.png)

You can [open the Disassembly view](../UserGuide.md#disassemble)
to debug step-by-step instructions at the assembly level:

![Debugging / Disassembly](../images/codelldb/disassembly.png)

## Language Support

If you need language support for Rust (completion, validation, etc.), you can [configure the Rust Language Server](../../user-defined-ls/rust-analyzer.md).

![Rust demo](../../images/user-defined-ls/rust-analyzer/demo_ls.gif)

# C++ Application

The `CodeLLDB` template maps Rust and Zig files. To debug a C or C++ program built with debug information, such as with
`clang++ -g`, add its files in the [Mappings tab](#configure-file-mappings), for instance with the file name patterns
`*.c`, `*.cpp` and `*.h`, so that you can set breakpoints in them. Then select the executable in the `File` field, as
for a [Rust application](#configure-the-executable-to-rundebug).

## Language Support

If you need language support for C++ files (completion, validation, etc.), you can [configure the Clangd Language Server](../../user-defined-ls/clangd.md).

# Zig Application

The `CodeLLDB` template maps `*.zig` files, so that you can set breakpoints in them, and has a `Launch Zig program`
configuration, which you select in `Debug configuration:` of the run configuration. Build the program with
`zig build`, whose default `Debug` mode has the debug information, and select the executable that it makes, such as
`zig-out/bin/<name>`, in the `File` field, as for a [Rust application](#configure-the-executable-to-rundebug).

## Language Support

If you need language support for Zig files (completion, validation, etc.), you can [configure the Zig Language Server (ZLS)](../../user-defined-ls/zls.md).

