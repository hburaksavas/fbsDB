package fbsdb;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.LocationEvent;
import org.eclipse.swt.browser.LocationListener;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/** Windows desktop shell; the workbench and JDBC host remain shared with headless mode. */
final class WindowsDesktop {
    private static volatile Display desktopDisplay;
    private static volatile Shell desktopShell;
    private static Shell owner(Display display){Shell active=display.getActiveShell();return active!=null?active:desktopShell;}
    static void closeWindow() {
        Display display=desktopDisplay;if(display==null||display.isDisposed())throw new IllegalStateException("No desktop window is open.");
        display.asyncExec(()->{for(Shell shell:display.getShells())if(!shell.isDisposed())shell.close();});
    }
    static Path pickTns() throws Exception {
        return pickFile(false,"Add tnsnames.ora",null,new String[]{"*.ora"});
    }
    static Path pickSql(boolean save,String name) throws Exception {
        return pickFile(save,save?"Save Oracle source":"Open Oracle source",name,new String[]{"*.sql;*.pks;*.pkb;*.prc;*.fnc;*.trg","*.*"});
    }
    static Path pickExport(String name,String format)throws Exception {
        if(!java.util.Set.of("csv","csv.gz","xlsx").contains(format))throw new IllegalArgumentException("Unsupported export format.");
        String extension="."+format;if(!name.toLowerCase(java.util.Locale.ROOT).endsWith(extension))name+=extension;
        return pickFile(true,"Export result",name,new String[]{"*"+extension});
    }
    static Path pickDirectory(String title) throws Exception {
        Display display=desktopDisplay;if(display==null||display.isDisposed())throw new IllegalStateException("The directory picker requires the Windows desktop window.");
        var result=new java.util.concurrent.CompletableFuture<Path>();
        display.asyncExec(()->{try{var dialog=new org.eclipse.swt.widgets.DirectoryDialog(owner(display));dialog.setText(title);String file=dialog.open();result.complete(file==null?null:Path.of(file));}catch(Exception e){result.completeExceptionally(e);}});
        return result.get();
    }
    static String workspaceName()throws Exception {
        Display display=desktopDisplay;if(display==null||display.isDisposed())throw new IllegalStateException("Workspace creation requires the desktop window.");
        var result=new java.util.concurrent.CompletableFuture<String>();
        display.asyncExec(()->{try {
            openWorkspaceName(owner(display),result);
        }catch(Exception e){result.completeExceptionally(e);}});return result.get();
    }
    static Shell openWorkspaceName(Shell parent,java.util.concurrent.CompletableFuture<String> result) {
        var dialog=new Shell(parent,SWT.DIALOG_TRIM|SWT.APPLICATION_MODAL);
        dialog.setText("Create SQL workspace");
        dialog.setLayout(new org.eclipse.swt.layout.GridLayout(2,false));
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
        Display display=desktopDisplay;if(display==null||display.isDisposed())throw new IllegalStateException("The TNS file picker requires the Windows desktop window.");
        var result=new java.util.concurrent.CompletableFuture<Path>();
        display.asyncExec(()->{try{var dialog=new org.eclipse.swt.widgets.FileDialog(owner(display),save?SWT.SAVE:SWT.OPEN);dialog.setText(title);dialog.setFilterExtensions(extensions);if(name!=null)dialog.setFileName(name);if(save)dialog.setOverwrite(true);String file=dialog.open();result.complete(file==null?null:Path.of(file));}catch(Exception e){result.completeExceptionally(e);}});
        return result.get();
    }
    static void open(URI url, boolean smoke, java.util.function.BooleanSupplier hostReady) throws Exception {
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
            Shell shell = new Shell(display);
            desktopShell=shell;
            shell.setText("fbsDB");
            shell.setLayout(new FillLayout());
            shell.setSize(1440, 960);
            shell.setMinimumSize(900, 600);
            Browser browser;
            try {
                browser = new Browser(shell, SWT.EDGE);
            } catch (org.eclipse.swt.SWTError error) {
                throw new IllegalStateException("WebView2 could not start. Install Microsoft Edge WebView2 Runtime (x64).", error);
            }
            browser.addLocationListener(new LocationListener() {
                @Override public void changing(LocationEvent event) {
                    if (!event.location.equals("about:blank") && !event.location.startsWith(url.toString())) event.doit = false;
                }
                @Override public void changed(LocationEvent event) { }
            });
            shell.open();
            browser.setUrl(url.toString());
            if (smoke) {
                long deadline = System.nanoTime() + 60_000_000_000L;
                display.timerExec(250, new Runnable() {
                    @Override public void run() {
                        if (shell.isDisposed()) return;
                        try {
                            ready[0] = hostReady.getAsBoolean() && Boolean.TRUE.equals(browser.evaluate("return !!(window.fbsdbJavaHost && document.querySelector('.monaco-editor textarea'));"));
                        } catch (org.eclipse.swt.SWTException ignored) { }
                        if (ready[0] || System.nanoTime() >= deadline) {
                            if (ready[0]) System.out.println("DESKTOP_SMOKE_OK: SWT/WebView2, Java bridge and Monaco mounted");
                            shell.close();
                        } else display.timerExec(250, this);
                    }
                });
            }
            while (!shell.isDisposed()) {
                if (!display.readAndDispatch()) display.sleep();
            }
        } finally {
            display.dispose();
            desktopDisplay=null;
            desktopShell=null;
        }
        if (smoke && !ready[0]) throw new IllegalStateException("Desktop smoke failed: Monaco did not mount within 60 seconds.");
    }
}
