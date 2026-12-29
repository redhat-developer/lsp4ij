# Ruby (rdbg) DAP server

To debug [Ruby](https://www.ruby-lang.org/) files, you can use the [Ruby rdbg](https://github.com/ruby/debug) DAP server.

Let’s debug the following `hello.rb` file:

```ruby
def main
  user = "hello world"
  puts user
end

if __FILE__ == $0
  main
end
```

![Set Breakpoint](../images/ruby-rdbg/set_breakpoint.png)

## Configure DAP server

1. [install Ruby](https://www.ruby-lang.org/en/documentation/installation/). 
After that open a terminal and type `ruby -v` to check Ruby is installed correctly. 

2. Use `gem install debug` to install the required `debug gem`, which gives the `rdbg` command. The installer of the
   template runs this command too when `rdbg` is missing, when a debug session starts, once you choose **Install** when
   LSP4IJ asks, as it installs the gem into your Ruby (see
   [Installers which install outside LSP4IJ](../../Installer.md#installers-which-install-outside-lsp4ij)). It needs
   `gem` on the PATH of your IDE. To [attach](#configure-the-ruby-file-to-rundebug-with-attach) to a program which you
   start with `rdbg` yourself, install the gem first: that debug session starts after your program.

   When your Ruby comes from [mise](https://mise.jdx.dev/) or [asdf](https://asdf-vm.com/), and the project sets no
   version of it, the debug session doesn't start, and a notification offers an action such as
   **Set Ruby 4.0.9 for This Project**, which then starts it.

3. Create a test file named `hello.rb` with a simple Ruby script that includes a `main()` function printing `"hello world"`

```ruby
def main
  user = "hello world"
  puts user
end

if __FILE__ == $0
  main
end
```

4. Create a DAP Run/Debug configuration:

   ![DAP Configuration Type](../images/DAP_config_type.png)

5. Next to `Debug adapter`, click on `New…`, which creates a debug adapter in
   `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol`. You can also create it there, with
   `+`, and then choose it in `Debug adapter`.

   ![Create a new debug adapter](../images/DAP_run_configuration_new.png)

6. It opens a new dialog to create DAP server: click `Choose template...` and select the `Ruby Debug` template:

   ![Select Template](../images/ruby-rdbg/select_template.png)

7. After clicking on `OK` button, the run configuration uses the new debug adapter:

   ![Select New server](../images/ruby-rdbg/select_new_server.png)

The template fills the settings of the debug adapter, which `Edit…` opens, in its `Server` tab:

![Server tab](../images/ruby-rdbg/server_tab.png)

 * the `command`, with which a [launch](#configure-the-ruby-file-to-rundebug-with-launch) starts `rdbg` on a free port,
   `${port}`, with the file to debug, `${file}` (see [LSP4IJ placeholders](../UserGuide.md#lsp4ij-placeholders)):

```
rdbg --open --port ${port} --stop-at-load "${file}"
```

 * the `Connect to the server by waiting` option is set to `Log pattern before proceeding` with:

```
DEBUGGER: Debugger can attach via TCP/IP (${address}:${port})
```

This means that the DAP client connects to `rdbg` when it prints this line, on its standard error, once it listens:

```
DEBUGGER: Debugger can attach via TCP/IP (127.0.0.1:60732)
DEBUGGER: wait for debugger connection...
```

An [attach](#configure-the-ruby-file-to-rundebug-with-attach) uses neither: it connects to an `rdbg` which you start
yourself.

> [!NOTE]
> A `Ruby Debug` debug adapter created from the template before LSP4IJ 0.31.0 has no command, and the log pattern
> `Debug server listening at `, which `rdbg` doesn't print, so that a launch waits forever: enter the command and the
> log pattern above in its `Server` tab, or create it again from the template.

8. Enable DAP server traces

If you wish to show DAP request/response traces when you will debug, you need to add `Trace` with `Modify options` in
the run configuration, and select `verbose`. The [`DAP Trace` tab](../UserGuide.md#dap-server-traces) shows them.

![Show DAP traces](../images/DAP_trace_tab.png)

![Set verbose traces](../images/ruby-rdbg/set_traces.png)

## Configure file mappings

To allows settings breakpoints to Ruby files, the debug adapter needs mappings, in its `Mappings` tab in the settings.
As you have created it from the `Ruby Debug` template, the template has filled the file mappings like this:

![File mappings](../images/ruby-rdbg/file_mappings.png)

## Configure the Ruby file to run/debug with launch

The run configuration opens on the `Launch` debug mode, with the `Debug current file with rdbg` configuration of the
debug adapter. The run starts `rdbg` with the command of the debug adapter, whose `${file}` is the `File` of the run
configuration, the path of `hello.rb`, or, without a `File`, the file of the selected editor.

`rdbg` debugs the program of its command. The DAP parameters of the launch configuration, `script`, `args` and
`askParameters`, are those of [vscode-rdbg](https://github.com/ruby/vscode-rdbg), the VS Code extension, which builds
the command of `rdbg` from them: `rdbg` itself doesn't read them. To give the program arguments, add them to the command
of the debug adapter, after `"${file}"`.

[Set a breakpoint](#set-breakpoint) in `hello.rb`, and start the run configuration in Debug mode: the program stops at
the breakpoint.

## Configure the Ruby file to run/debug with attach

The `Ruby Debug` debug adapter has an `Attach with rdbg` configuration, which the run configuration uses in the `Attach`
debug mode:

![DAP run configuration](../images/ruby-rdbg/run_configuration.png)

1. Select `Attach` as `Debug Mode`: the template also has a launch configuration, so the run configuration opens on
   `Launch`.
2. The DAP parameters of the attach configuration, which the run configuration shows read only, are:

```json
{
  "type": "rdbg",
  "name": "Attach with rdbg",
  "request": "attach",
  "localfs": true
}
```

`localfs` tells rdbg that the program runs on the same file system as the IDE. When it attaches, rdbg maps the files of
the program to the local files only with `localfs` or `localfsMap`, so without it no breakpoint is hit. For a program on
another machine, use `localfsMap` instead.

Leave `Start the debug adapter, and send it the attach request` unchecked: you start `rdbg` yourself in a terminal, and
the configuration connects to it at the address and port.

The `Port`, on the line under `Attach`, is empty: the run configuration uses the one of the debug adapter, `$port`,
which the empty field shows in grey, and which means that the `port` of the DAP parameters is the port. The
configuration of the template has no `port`, so click `Edit DAP parameters`, which gives the run configuration its own
copy of the DAP parameters, and add the port of `rdbg` to it, `"port": 12345` for the command below. Until then, the
dialog shows the error `Attach port is missing`. You can see on the right of the field the value of the port:

![Attach fields preview](../images/ruby-rdbg/attach_fields_preview.png)

If you don't want to use the DAP parameters, type the address and the port of `rdbg` in the `Address` and the `Port`
fields, as `localhost` and `12345`: the run configuration then has its own address and port, which the debug adapter's
don't change. An empty `Address` connects to the local machine.

![Attach fields forced](../images/ruby-rdbg/attach_fields_forced.png)

## Set Breakpoint

After applying the run configuration, you should set a breakpoint to files which matches file mappings.
Set a breakpoint in the `hello.rb` file.

![Set Breakpoint](../images/ruby-rdbg/set_breakpoint.png)

## Start Ruby program in a Terminal

Open an `IntelliJ Terminal` (or other terminal), navigate to the directory containing your test file
and execute the following command to start the debug server:

```
rdbg --open --port 12345 hello.rb
```

This will make the script wait for a debugger to attach.

![Start program](../images/ruby-rdbg/start_program.png)

## Debugging

To attach, check first that the port which the run configuration shows next to `Port` is the one where `rdbg` listens,
`12345`.

You can start the run configuration in either Run or Debug mode. Once started, with `Trace` on, you should see the DAP
messages in the `DAP Trace` tab.

![Debugging / DAP Trace](../images/DAP_trace_tab.png)

You will also see `Threads` and `Variables`.

![Debugging / Threads](../images/ruby-rdbg/debug_threads_tab.png)

As [rdbg](https://github.com/ruby/debug) supports completion, you can use it while debugging:

![Completion](../images/ruby-rdbg/completion.png)
