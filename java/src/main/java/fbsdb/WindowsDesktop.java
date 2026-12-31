package fbsdb;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.LocationEvent;
import org.eclipse.swt.browser.LocationListener;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/** Windows desktop shell; the workbench and JDBC host remain shared with headless mode. */
final class WindowsDesktop {
    private static volatile Display desktopDisplay;
    private record Window(String token,Shell shell,Browser browser,String url) {}
    private static volatile Window window;
    static boolean registered(String token){var open=window;return open!=null&&open.token().equals(token);}
    static com.google.gson.JsonObject appearance(String token,String cmd,com.google.gson.JsonObject data) {
        var reply=cmd.equals("ui.setTheme")?DesktopAppearance.theme(Contract.text(data,"theme","default")):null;
        if(token==null||cmd.equals("ui.setZoom")||(reply!=null&&reply.has("error")))return reply;
        var window=requireWindow(token);
        desktopDisplay.asyncExec(()->{
            if(!window.shell().isDisposed())DesktopAppearance.apply(window.shell(),window.browser(),cmd,data,reply);
        });
        return reply;
    }
    private static Window requireWindow(String token) {
        var open=window;
        if(open==null||!open.token().equals(token))throw new IllegalStateException("This session has no open desktop window.");
        return open;
    }
    static void closeWindow(String token) {
        var shell=requireWindow(token).shell();
        desktopDisplay.asyncExec(()->{if(!shell.isDisposed())shell.dispose();});
    }
    private static Shell owner() {
        var open=window;
        if(open==null)throw new IllegalStateException("The desktop window has closed.");
        return open.shell();
    }
    static Path pickImport() throws Exception {
        return pickFile(false,"Import a file",null,new String[]{"*.csv;*.txt;*.tsv;*.xlsx","*.*"});
    }
    static Path pickTns() throws Exception {
        return pickFile(false,"Add tnsnames.ora",null,new String[]{"*.ora"});
    }
    static Path pickSql(boolean save,String name) throws Exception {
        if(save&&name!=null&&!name.contains("."))name+=".sql";
        return pickFile(save,save?"Save Oracle source":"Open Oracle source",name,new String[]{"*.sql;*.pks;*.pkb;*.prc;*.fnc;*.trg","*.*"});
    }
    static Path pickExport(String name,String format)throws Exception {
        if(!java.util.Set.of("csv","csv.gz","xlsx").contains(format))throw new IllegalArgumentException("Unsupported export format.");
        String extension="."+format;if(!name.toLowerCase(java.util.Locale.ROOT).endsWith(extension))name+=extension;
        return pickFile(true,"Export result",name,new String[]{"*"+extension});
    }
    static Path pickDirectory(String title) throws Exception {
        Display display=desktopDisplay;if(display==null||display.isDisposed())throw new IllegalStateException("The directory picker requires the Windows desktop window.");
        Shell owner=owner();
        var result=new java.util.concurrent.CompletableFuture<Path>();
        display.asyncExec(()->{try{result.complete(openDirectory(owner,title,null));}catch(Exception e){result.completeExceptionally(e);}});
        return result.get();
    }
    static Path openDirectory(Shell parent,String title,Path initial) {
        var dialog=new org.eclipse.swt.widgets.DirectoryDialog(parent);
        dialog.setText(title);
        if(initial!=null)dialog.setFilterPath(initial.toString());
        String file=dialog.open();
        return file==null?null:Path.of(file);
    }
    static String workspaceName(Path selectedParent)throws Exception {
        Display display=desktopDisplay;if(display==null||display.isDisposed())throw new IllegalStateException("Workspace creation requires the desktop window.");
        Shell owner=owner();
        var result=new java.util.concurrent.CompletableFuture<String>();
        display.asyncExec(()->{try {
            openWorkspaceName(owner,selectedParent,result);
        }catch(Exception e){result.completeExceptionally(e);}});return result.get();
    }
    static Shell openWorkspaceName(Shell parent,Path selectedParent,java.util.concurrent.CompletableFuture<String> result) {
        var dialog=new Shell(parent,SWT.DIALOG_TRIM|SWT.APPLICATION_MODAL);
        dialog.setText("Create SQL workspace");
        dialog.setLayout(new org.eclipse.swt.layout.GridLayout(2,false));
        var location=new org.eclipse.swt.widgets.Label(dialog,SWT.WRAP);
        location.setText("Parent folder: "+selectedParent.toString().replace("&","&&"));
        var locationLayout=new org.eclipse.swt.layout.GridData(SWT.FILL,SWT.CENTER,true,false,2,1);
        locationLayout.widthHint=340;
        location.setLayoutData(locationLayout);
        var label=new org.eclipse.swt.widgets.Label(dialog,SWT.NONE);
        label.setText("Workspace folder name");
        label.setLayoutData(new org.eclipse.swt.layout.GridData(SWT.FILL,SWT.CENTER,true,false,2,1));
        var input=new org.eclipse.swt.widgets.Text(dialog,SWT.BORDER);
        input.setText("sql-workspace");
        var layout=new org.eclipse.swt.layout.GridData(SWT.FILL,SWT.CENTER,true,false,2,1);
        layout.widthHint=340;
        input.setLayoutData(layout);
        var hint=new org.eclipse.swt.widgets.Label(dialog,SWT.WRAP);
        var hintLayout=new org.eclipse.swt.layout.GridData(SWT.FILL,SWT.CENTER,true,false,2,1);
        hintLayout.widthHint=340;
        hintLayout.heightHint=input.getLineHeight()*2;
        hint.setLayoutData(hintLayout);
        var create=new org.eclipse.swt.widgets.Button(dialog,SWT.PUSH);
        create.setText("Create workspace");
        var cancel=new org.eclipse.swt.widgets.Button(dialog,SWT.PUSH);
        cancel.setText("Cancel");
        input.addListener(SWT.Modify,event->{
            String error=WorkspaceTemplates.folderNameError(input.getText());
            create.setEnabled(error.isEmpty());
            hint.setText(error);
        });
        create.addListener(SWT.Selection,event->{
            if(!create.isEnabled())return;
            result.complete(input.getText());
            dialog.dispose();
        });
        cancel.addListener(SWT.Selection,event->dialog.close());
        dialog.setDefaultButton(create);
        dialog.addListener(SWT.Dispose,event->result.complete(null));
        dialog.pack();
        dialog.open();
        input.selectAll();
        input.setFocus();
        return dialog;
    }
    private static Path pickFile(boolean save,String title,String name,String[] extensions) throws Exception {
        Display display=desktopDisplay;if(display==null||display.isDisposed())throw new IllegalStateException("The file picker requires the Windows desktop window.");
        Shell owner=owner();
        var result=new java.util.concurrent.CompletableFuture<Path>();
        display.asyncExec(()->{try{var dialog=new org.eclipse.swt.widgets.FileDialog(owner,save?SWT.SAVE:SWT.OPEN);dialog.setText(title);dialog.setFilterExtensions(extensions);if(name!=null)dialog.setFileName(name);if(save)dialog.setOverwrite(true);String file=dialog.open();result.complete(file==null?null:Path.of(file));}catch(Exception e){result.completeExceptionally(e);}});
        return result.get();
    }
    static void setWindowIcons(Shell shell) {
        // AppIcon.ico stores PNG frames. SWT's ICO decoder expects bitmap frames.
        try (var stream = WindowsDesktop.class.getResourceAsStream("/AppIcon.ico")) {
            if (stream == null) return;
            byte[] bytes = stream.readAllBytes();
            var directory = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int count = Short.toUnsignedInt(directory.getShort(4));
            var icons = new Image[count];
            shell.addDisposeListener(event -> {
                for (Image icon : icons) if (icon != null) icon.dispose();
            });
            for (int i = 0; i < count; i++) {
                int entry = 6 + i * 16;
                int length = directory.getInt(entry + 8);
                int offset = directory.getInt(entry + 12);
                icons[i] = new Image(shell.getDisplay(), new java.io.ByteArrayInputStream(bytes, offset, length));
            }
            shell.setImages(icons);
        } catch (java.io.IOException | RuntimeException error) {
            System.err.println("Cannot load fbsDB window icons: " + error.getMessage());
        }
    }

    private static Window createWindow(Display display,URI url) {
        Shell shell = new Shell(display);
        setWindowIcons(shell);
        shell.setText("fbsDB");
        shell.setLayout(new FillLayout());
        var area = shell.getMonitor().getClientArea();
        int width = Math.min(1440, area.width);
        int height = Math.min(960, area.height);
        shell.setMinimumSize(Math.min(900, width), Math.min(600, height));
        shell.setBounds(area.x + (area.width - width) / 2, area.y + (area.height - height) / 2, width, height);
        Browser browser;
        try {
            browser = new Browser(shell, SWT.EDGE);
        } catch (org.eclipse.swt.SWTError error) {
            shell.dispose();
            throw new IllegalStateException("WebView2 could not start. Install Microsoft Edge WebView2 Runtime (x64).", error);
        }
        browser.addLocationListener(new LocationListener() {
            @Override public void changing(LocationEvent event) {
                // The PDF value preview is a frame showing data this page made itself.
                if (!event.top && event.location.startsWith("blob:" + url.resolve("/"))) return;
                if (!event.location.equals("about:blank") && !event.location.startsWith(url.toString())) event.doit = false;
            }
            @Override public void changed(LocationEvent event) { }
        });
        String token=java.util.UUID.randomUUID().toString();
        var created=new Window(token,shell,browser,url+"?desktop="+token);
        window=created;
        shell.addListener(SWT.Dispose,event->window=null);
        return created;
    }
    interface Host { URI start(Splash splash) throws Exception; }
    // The page limits its own wait for the editor. This is for a page that never reports at all: its window is shown as it is.
    private static final long SPLASH_LIMIT_NANOS=TimeUnit.SECONDS.toNanos(20);
    /** Keeps the splash until the workbench reports ready, then prepares the driver and swaps the windows. */
    private static void revealWhenReady(Splash splash,Window main,java.util.function.BooleanSupplier hostReady) {
        long limit=System.nanoTime()+SPLASH_LIMIT_NANOS;
        desktopDisplay.timerExec(30,new Runnable(){
            private CompletableFuture<Void> driver;
            @Override public void run() {
                if(main.shell().isDisposed()){splash.dispose();return;}
                // Closed while WebView2 was being created, when there was no window to close yet.
                if(splash.isDisposed()){main.shell().dispose();return;}
                if(driver==null&&hostReady.getAsBoolean()) {
                    splash.step(3);
                    // Connecting would load it anyway; a failure is reported there.
                    driver=CompletableFuture.runAsync(()->{
                        try{Class.forName("oracle.jdbc.OracleDriver");}catch(ClassNotFoundException|LinkageError ignored){}
                    });
                }
                boolean done=driver!=null&&driver.isDone();
                if(!done&&System.nanoTime()<limit){desktopDisplay.timerExec(30,this);return;}
                if(done)splash.step(4);
                main.shell().open();
                main.shell().forceActive();
                desktopDisplay.asyncExec(splash::dispose);
            }
        });
    }
    static void open(Host host, String version, boolean smoke, java.util.function.BooleanSupplier hostReady) throws Exception {
        if (!System.getProperty("os.name").startsWith("Windows")
                || !System.getProperty("os.arch").equals("amd64")) {
            throw new IllegalStateException("The desktop JAR requires Windows x64 and Java 21 x64. Use --no-browser for the HTTP host.");
        }
        Path profile = Path.of(System.getProperty("org.eclipse.swt.browser.EdgeDataDir",
                Path.of(System.getenv().getOrDefault("LOCALAPPDATA", System.getProperty("user.home")),
                        "fbsDB", "java-webview2").toString()));
        Files.createDirectories(profile);
        System.setProperty("org.eclipse.swt.browser.EdgeDataDir", profile.toString());
        Display.setAppName("fbsDB");
        Display display = new Display();
        desktopDisplay=display;
        boolean[] ready = { false };
        try {
            var splash=new Splash(display,DesktopAppearance.savedTokens(),version,()->{
                var open=window;if(open!=null)open.shell().dispose();
            });
            splash.open();
            var started=new CompletableFuture<URI>();
            Thread.ofVirtual().start(()->{try{started.complete(host.start(splash));}catch(Throwable error){started.completeExceptionally(error);}});
            URI url=splash.await(started);
            if(url==null){
                // Closed while the host was starting: let it finish, so the caller can stop it.
                started.handle((ignored,error)->null).join();
                return;
            }
            splash.step(2);
            var main=createWindow(display,url);
            var shell=main.shell();
            var browser=main.browser();
            browser.addProgressListener(org.eclipse.swt.browser.ProgressListener.completedAdapter(event->splash.status("Loading the SQL workbench…")));
            // Opens maximized; its normal size stays for Restore. The page loads behind the splash at the maximized size, so nothing moves when it appears.
            shell.setMaximized(true);
            var area=shell.getMonitor().getClientArea();
            var trim=shell.computeTrim(0,0,0,0);
            // A maximized window shows its title bar but not its frame, which is as thick at the top and bottom as at the sides.
            browser.setBounds(0,0,area.width,area.height-(trim.height-trim.width));
            browser.setUrl(main.url());
            revealWhenReady(splash,main,hostReady);
            if (smoke) {
                long deadline = System.nanoTime() + 60_000_000_000L;
                display.timerExec(250, new Runnable() {
                    @Override public void run() {
                        if (shell.isDisposed()) return;
                        try {
                            ready[0] = hostReady.getAsBoolean() && shell.isVisible() && splash.isDisposed() && Boolean.TRUE.equals(browser.evaluate("return !!(window.fbsdbJavaHost && !document.getElementById('startup') && document.querySelector('.monaco-editor textarea'));"));
                        } catch (org.eclipse.swt.SWTException ignored) { }
                        if (ready[0] || System.nanoTime() >= deadline) {
                            if (ready[0]) System.out.println("DESKTOP_SMOKE_OK: SWT/WebView2, Java bridge and Monaco mounted");
                            shell.close();
                        } else display.timerExec(250, this);
                    }
                });
            }
            while (window!=null) {
                if (!display.readAndDispatch()) display.sleep();
            }
        } finally {
            display.dispose();
            desktopDisplay=null;
            window=null;
        }
        if (smoke && !ready[0]) throw new IllegalStateException("Desktop smoke failed: Monaco did not mount within 60 seconds.");
    }
}
