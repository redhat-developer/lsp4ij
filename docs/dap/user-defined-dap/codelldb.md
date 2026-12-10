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

2. In the `Server` tab, click on `create a new server`:

   ![Create a new server](../images/DAP_server_create_link.png)

3. A new dialog will open to create a DAP server. Select the `CodeLLDB` template:

   ![Select Template](../images/codelldb/select_template.png)

4. After clicking the `OK` button, the new server will be selected and the configuration automatically pre-filled:

![Select New server](../images/codelldb/select_new_server.png)

The command of the template is `"$USER_HOME$/.lsp4ij/dap/codelldb/extension/adapter/codelldb"` (`codelldb.exe` on
Windows), where the installer of the template puts CodeLLDB (see [Debugging](#debugging)). To use a CodeLLDB that you
installed yourself, replace `$USER_HOME$/.lsp4ij/dap/codelldb` with the folder where you extracted the `.vsix` file of a
[CodeLLDB release](https://github.com/vadimcn/codelldb/releases), and empty the `Installer` tab, so that LSP4IJ doesn't
install CodeLLDB.

5. Enable DAP server traces

If you wish to show DAP request/response traces when you will debug:

![Show DAP traces](../images/codelldb/traces_in_console.png)

you need to select `Trace` with `verbose`.

![Set verbose traces](../images/codelldb/set_traces.png)

## Configure file mappings

To allows settings breakpoints to Rust files, you need configure mappings in the `Mappings` tab.
As you have selected `CodeLLDB` server, it will automatically populate the file mappings like this:

![File mappings](../images/codelldb/file_mappings.png)

## Configure the executable to run/debug

Since you selected the `CodeLLDB` server, the `Launch` configuration will be automatically populated like this:

1. `Launch` as `Debug mode` should be selected.
2. The DAP parameters of the launch should look like this:

```json
{
  "type": "lldb",
  "name": "Launch Rust file",
  "request": "launch",
  "program": "${file}",
  "cwd": "${workspaceFolder}"
}
```

You also need to `select the executable` in the `File` field:

![DAP Configuration/Configuration](../images/codelldb/configuration_tab.png)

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

If you encounter an error during installation, go to the `Installer` tab, update the 
[Installer Descriptor](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md)
, and run `Run Installation` again:

![Installer](../images/codelldb/installer_tab.png)

Once started, you should see DAP traces in the console:

![Debugging / Console](../images/codelldb/traces_in_console.png)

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
configuration, which you select in `Use the launch configuration:` of the `Configuration` tab. Build the program with
`zig build`, whose default `Debug` mode has the debug information, and select the executable that it makes, such as
`zig-out/bin/<name>`, in the `File` field, as for a [Rust application](#configure-the-executable-to-rundebug).

## Language Support

If you need language support for Zig files (completion, validation, etc.), you can [configure the Zig Language Server (ZLS)](../../user-defined-ls/zls.md).

