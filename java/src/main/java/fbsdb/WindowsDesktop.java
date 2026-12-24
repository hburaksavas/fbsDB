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
    private record Window(String id,String label,Shell shell,Browser browser,String url,URI base,
                          java.util.function.Consumer<String> release,CompletableFuture<Void> ready) {}
    private static int nextWindow;
    private static final String draftGroup=java.util.UUID.randomUUID().toString();
    private static final java.util.Set<String> staging=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static void refreshWindows(){
        for(var window:windows.values())if(!window.browser().isDisposed()&&!staging.contains(window.id()))
            window.browser().execute("window.dispatchEvent(new Event('fbsdb-windows-changed'))");
    }
    private static Window prepareWindow(Window from) {
        var created=new CompletableFuture<Window>();
        desktopDisplay.asyncExec(()->{
            try{
                if(from.shell().isDisposed())throw new IllegalStateException("The source window has closed.");
                int number=nextWindow++;
                var window=createWindow(desktopDisplay,from.base(),"window-"+number,"Window "+number,from.release());
                staging.add(window.id());
                window.browser().setData("started",true);
                window.shell().layout();
                created.complete(window);
            }catch(Exception|org.eclipse.swt.SWTError error){created.completeExceptionally(error);}
        });
        return created.join();
    }
    private static void startSecond() {
        // The main renderer collects previous window drafts before requesting window.state.
        // Do not let a fresh secondary editor overwrite its recovery key during startup.
        var second=windows.values().stream().filter(w->w.id().equals("second")).findFirst().orElse(null);
        if(second==null)return;
        desktopDisplay.asyncExec(()->{
            if(second.browser().isDisposed()||second.browser().getData("started")!=null)return;
            second.browser().setData("started",true);
            second.shell().open();
            second.browser().setUrl(second.url());
        });
    }
    private static final java.util.Map<String,Window> windows=new java.util.concurrent.ConcurrentHashMap<>();
    static boolean registered(String token){return windows.containsKey(token);}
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
        Window window=token==null?null:windows.get(token);
        if(window==null)throw new IllegalStateException("This session has no open desktop window.");
        return window;
    }
    private static final java.util.Map<String,BrowserSession> sessions=new java.util.concurrent.ConcurrentHashMap<>();
    static void detach(BrowserSession session){sessions.remove(session.windowToken,session);}
    static com.google.gson.JsonObject windowList(BrowserSession session) {
        String token=session.windowToken;
        if(token==null)return Contract.object("type","window.list","current","main","label","Main Window",
            "windows",java.util.List.of(Contract.object("id","main","label","Main Window")));
        var current=requireWindow(token);
        sessions.put(token,session);
        current.ready().complete(null);
        if(current.id().equals("main"))startSecond();
        var items=windows.values().stream().filter(w->!staging.contains(w.id())||w==current).sorted(java.util.Comparator.comparing(Window::id))
            .map(w->Contract.object("id",w.id(),"label",w.label())).toList();
        return Contract.object("type","window.list","current",current.id(),"label",current.label(),"windows",items);
    }
    static com.google.gson.JsonObject move(BrowserSession source,String tabId,String requestId,com.google.gson.JsonObject data){
        Window staged=null;
        try{
            var from=requireWindow(source.windowToken);
            String requested=Contract.text(data,"target","");
            if(data.has("closeWindow")&&data.get("closeWindow").getAsBoolean())
                if(from.id().equals("main")||!requested.equals("main"))
                    throw new IllegalStateException("Only secondary windows can return tabs to the main window on close.");
            var ids=TabTransfer.validate(from.id(),tabId,data);
            if(requested.equals("new")){
                var fresh=prepareWindow(from);
                staged=fresh;
                desktopDisplay.asyncExec(()->{
                    try{
                        if(!fresh.browser().setUrl(fresh.url()))throw new IllegalStateException("Could not load the new window.");
                    }catch(Exception|org.eclipse.swt.SWTError error){fresh.ready().completeExceptionally(error);}
                });
                fresh.ready().orTimeout(30,TimeUnit.SECONDS).join();
            }else if(staging.contains(requested))throw new IllegalStateException("The destination window is still loading.");
            String target=staged==null?requested:staged.id();
            source.awaitReads(ids);
            var incoming=Contract.object("type","window.incoming","from",from.id(),"fromLabel",from.label(),"transfer",data.get("transfer"));
            String encoded=new com.google.gson.Gson().toJson(incoming);
            var result=new java.util.concurrent.CompletableFuture<com.google.gson.JsonObject>();
            desktopDisplay.syncExec(()->{
                try{
                    var entry=windows.entrySet().stream().filter(e->e.getValue().id().equals(target)).findFirst()
                        .orElseThrow(()->new IllegalStateException("The destination window has closed."));
                    var to=entry.getValue();
                    var destination=sessions.get(entry.getKey());
                    if(destination==null||sessions.get(source.windowToken)!=source)
                        throw new IllegalStateException("Wait for both windows to finish loading.");
                    var script="return window.fbsdbJavaHost.acceptTransfer('"+destination.clientId+"',"+encoded+");";
                    source.transferTo(destination,ids,()->{
                        String check="return window.fbsdbJavaHost.canReleaseTransfer("+new com.google.gson.Gson().toJson(requestId)+");";
                        if(!Boolean.TRUE.equals(from.browser().evaluate(check)))
                            throw new IllegalStateException("The source tab changed. Retry the move.");
                        return Boolean.TRUE.equals(to.browser().evaluate(script));
                    });
                    result.complete(Contract.object("type","window.moved","target",target,"label",to.label()));
                    if(staging.remove(target)){
                        to.shell().open();
                        refreshWindows();
                    }
                }catch(Exception|org.eclipse.swt.SWTError failure){result.completeExceptionally(failure);}
            });
            return result.join();
        }catch(RuntimeException failure){
            var unused=staged;
            if(unused!=null&&staging.contains(unused.id())&&desktopDisplay!=null&&!desktopDisplay.isDisposed())
                desktopDisplay.asyncExec(()->{if(!unused.shell().isDisposed())unused.shell().dispose();});
            Throwable cause=failure.getCause()==null?failure:failure.getCause();
            String reason=cause instanceof IllegalStateException?cause.getMessage():"The tab transfer could not be completed.";
            return Contract.object("type","window.moveFailed","message",reason);
        }
    }
    static void closeWindow(String token) {
        var shell=requireWindow(token).shell();
        // The renderer has already acknowledged the transfer or has no tabs to return.
        desktopDisplay.asyncExec(()->{if(!shell.isDisposed())shell.dispose();});
    }
    static void focusWindow(String token,String target) {
        requireWindow(token);
        var shell=windows.values().stream().filter(w->w.id().equals(target)).findFirst()
            .orElseThrow(()->new IllegalStateException("The selected window has closed.")).shell();
        desktopDisplay.asyncExec(()->{if(!shell.isDisposed()){shell.setMinimized(false);shell.forceActive();}});
    }
    private static final ThreadLocal<String> caller=new ThreadLocal<>();
    static void enter(String token){caller.set(token);}
    static void leave(){caller.remove();}
    private static Shell owner(){return requireWindow(caller.get()).shell();}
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

    private static Window createWindow(Display display,URI url,String id,String label,java.util.function.Consumer<String> release) {
        Shell shell = new Shell(display);
        setWindowIcons(shell);
        shell.setText(id.equals("main")?"fbsDB":"fbsDB — "+label);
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
        var window=new Window(id,label,shell,browser,url+"?window="+id+"&desktop="+token+"&draftGroup="+draftGroup,url,release,new CompletableFuture<>());
        windows.put(token,window);
        if(!id.equals("main"))shell.addListener(SWT.Close,event->{
            if(windows.values().stream().noneMatch(w->w.id().equals("main")))return;
            event.doit=false;
            browser.execute("window.dispatchEvent(new Event('fbsdb-close-requested'))");
        });
        shell.addListener(SWT.Dispose,event->{
            windows.remove(token);
            staging.remove(id);
            window.ready().completeExceptionally(new IllegalStateException("The window closed before loading."));
            if(windows.isEmpty())return; // Main.close drains the last renderer synchronously.
            release.accept(token);
            if(id.equals("main")) {
                for(var peer:windows.values())if(peer.browser().getData("started")==null)peer.shell().dispose();
            }
            display.asyncExec(WindowsDesktop::refreshWindows);
        });
        return window;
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
                if(splash.isDisposed()){for(var window:java.util.List.copyOf(windows.values()))window.shell().dispose();return;}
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
    static void open(Host host, String version, boolean smoke, java.util.function.BooleanSupplier hostReady,
                     boolean twoWindows,java.util.function.Consumer<String> release) throws Exception {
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
        nextWindow=twoWindows?3:2;
        boolean[] ready = { false };
        try {
            var splash=new Splash(display,DesktopAppearance.savedTokens(),version,()->{
                for(var window:java.util.List.copyOf(windows.values()))window.shell().dispose();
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
            var main=createWindow(display,url,"main","Main Window",release);
            var shell=main.shell();
            var browser=main.browser();
            if(twoWindows&&!smoke)createWindow(display,url,"second","Window 2",release);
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
            while (!windows.isEmpty()) {
                if (!display.readAndDispatch()) display.sleep();
            }
        } finally {
            display.dispose();
            desktopDisplay=null;
            windows.clear();
        }
        if (smoke && !ready[0]) throw new IllegalStateException("Desktop smoke failed: Monaco did not mount within 60 seconds.");
    }
}
