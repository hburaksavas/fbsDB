package fbsdb;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import com.sun.jna.Native;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.*;
import com.sun.jna.ptr.IntByReference;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.*;

/** Interactive Windows check. Use the real SWT name dialog with an isolated parent directory. */
public final class WorkspaceDialogChecks {
    static void require(boolean ok,String message) {
        if(!ok)throw new AssertionError(message);
    }
    static <T extends Control> T control(Shell dialog,Class<T> type,String label) {
        for(Control child:dialog.getChildren()) {
            if(type.isInstance(child)&&(label==null||child instanceof Button b&&label.equals(b.getText())))return type.cast(child);
        }
        throw new AssertionError("Missing "+type.getSimpleName()+" "+label);
    }
    // Only address the native chooser owned by this test shell. Never send global keystrokes.
    static void answerPicker(long owner,String title,boolean accept) {
        var api=User32.INSTANCE;
        long start=System.nanoTime();
        boolean[] sent={false};
        while(System.nanoTime()-start<12_000_000_000L) {
            api.EnumWindows((window,unused)->{
                var pid=new IntByReference();
                api.GetWindowThreadProcessId(window,pid);
                if(pid.getValue()!=ProcessHandle.current().pid()||!api.IsWindowVisible(window))return true;
                var parent=api.GetWindow(window,new DWORD(4)); // GW_OWNER
                if(parent==null||com.sun.jna.Pointer.nativeValue(parent.getPointer())!=owner)return true;
                char[] buffer=new char[256];
                api.GetClassName(window,buffer,buffer.length);
                if(!Native.toString(buffer).equals("#32770"))return true;
                api.GetWindowText(window,buffer,buffer.length);
                if(!Native.toString(buffer).equals(title))return true;
                api.PostMessage(window,0x0111,new WPARAM(accept?1:2),new LPARAM(0)); // WM_COMMAND, IDOK / IDCANCEL
                sent[0]=true;
                return false;
            },null);
            if(sent[0])return;
            java.util.concurrent.locks.LockSupport.parkNanos(50_000_000);
        }
        throw new AssertionError("Windows folder picker did not appear");
    }
    static void verifyCreation(Shell owner,Path directory)throws Exception {
        Path parent=Files.createDirectory(directory.resolve("Şablonlar"));
        Path settings=directory.resolve("settings.json");
        var store=new ConnectionStore(settings);
        store.updateState(s->s.addProperty("lastWorkspace",directory.toString()));
        owner.setSize(400,160);
        owner.open();
        for(String action:List.of("cancel-picker","cancel-name","oracle-package","migrations","blank","duplicate")) {
            byte[] before=Files.readAllBytes(settings);
            boolean duplicate=action.equals("duplicate");
            String name="Çalışma-"+(duplicate?"oracle-package":action);
            boolean cancelPicker=action.equals("cancel-picker");
            var workspace=new Workspace(store,new Workspace.CreationDialogs(){
                public Path parent(String title) {
                    long handle=owner.handle;
                    var answer=CompletableFuture.runAsync(()->answerPicker(handle,title,!cancelPicker));
                    Path selected=WindowsDesktop.openDirectory(owner,title,parent);
                    answer.join();
                    require(cancelPicker?selected==null:parent.equals(selected),"unexpected folder selection: "+selected);
                    return selected;
                }
                public String name(Path selectedParent) {
                    require(!cancelPicker,"cancelled picker must skip name prompt");
                    var result=new CompletableFuture<String>();
                    var dialog=WindowsDesktop.openWorkspaceName(owner,selectedParent,result);
                    control(dialog,Text.class,null).setText(name);
                    if(action.equals("cancel-name"))dialog.close();
                    else dialog.getDefaultButton().notifyListeners(SWT.Selection,new Event());
                    return result.join();
                }
            });
            boolean cancel=action.startsWith("cancel-");
            Path target=parent.resolve(name);
            if(duplicate) {
                Path draft=target.resolve("packages/example_api.pks");
                Files.writeString(draft,"-- local edits");
                try {
                    workspace.dispatch("workspace.create",Contract.object("template","oracle-package"));
                    throw new AssertionError("Existing workspace must not be replaced");
                } catch(java.nio.file.FileAlreadyExistsException expected) {
                    require(Files.readString(draft).equals("-- local edits"),"existing draft preserved");
                    require(Arrays.equals(before,Files.readAllBytes(settings)),"duplicate changed active workspace");
                }
                System.out.println("Passed Windows workspace picker: duplicate");
                continue;
            }
            var state=workspace.dispatch("workspace.create",Contract.object("template",cancel?"blank":action));
            if(cancel) {
                require(Arrays.equals(before,Files.readAllBytes(settings)),"cancellation changed settings");
                require(state.get("root").getAsString().equals(directory.toString()),"previous workspace retained");
                try(var children=Files.list(parent)){require(children.findAny().isEmpty(),"unexpected files after cancel");}
            } else {
                require(state.get("root").getAsString().equals(target.toString()),"selected workspace");
                var saved=new ConnectionStore(settings).state();
                require(saved.get("lastWorkspace").getAsString().equals(target.toString()),"persistent workspace");
                require(saved.getAsJsonArray("recentWorkspaces").get(0).getAsString().equals(target.toString()),"recent workspace");
                require(Files.isDirectory(target),"workspace created");
                if(action.equals("blank"))try(var children=Files.list(target)){
                    require(children.findAny().isEmpty(),"blank template must be empty");
                }
                require(Files.exists(target.resolve("packages/example_api.pks"))==action.equals("oracle-package"),"package draft");
                require(Files.exists(target.resolve("migrations/V001__initial.sql"))==action.equals("migrations"),"migration draft");
            }
            System.out.println("Passed Windows workspace picker: "+action);
        }
    }
    public static void main(String[] args)throws Exception {
        var display=new Display();
        var directory=Files.createTempDirectory("fbsdb-swt-name-");
        try {
            var owner=new Shell(display);
            for(String action:List.of("cancel","close","accept")) {
                var result=new CompletableFuture<String>();
                var dialog=WindowsDesktop.openWorkspaceName(owner,directory,result);
                require(dialog.isVisible()&&dialog.getParent()==owner,"visible owned dialog");
                var input=control(dialog,Text.class,null);
                var hint=Arrays.stream(dialog.getChildren()).filter(c->c instanceof Label l&&l.getText().isEmpty()&&(c.getStyle()&SWT.WRAP)!=0)
                    .map(Label.class::cast).findFirst().orElseThrow();
                var create=dialog.getDefaultButton();
                require(input.getText().equals("sql-workspace")&&create.isEnabled(),"default name");
                for(String invalid:List.of(""," ",".","..","..\\outside","a/b","C:drive","NUL.sql","com1","LPT².txt","name.","name ","a".repeat(256))) {
                    input.setText(invalid);
                    require(!create.isEnabled()&&!result.isDone()&&!hint.getText().isBlank(),"must reject "+invalid);
                }
                String name="Çalışma-"+action;
                input.setText(name);
                require(create.isEnabled()&&hint.getText().isEmpty(),"valid name after correction");
                if(action.equals("cancel"))control(dialog,Button.class,"Cancel").notifyListeners(SWT.Selection,new Event());
                else if(action.equals("close"))dialog.close();
                else create.notifyListeners(SWT.Selection,new Event());
                require(dialog.isDisposed()&&result.isDone(),"dialog completed");
                if(action.equals("close")||action.equals("cancel")) {
                    require(result.join()==null,"cancelled name");
                    continue;
                }
                require(name.equals(result.join()),"Unicode name");
            }
            System.out.println("Passed SWT workspace name validation, cancel, close and Unicode input checks.");
            verifyCreation(owner,directory);
        } finally {
            display.dispose();
            try(var paths=Files.walk(directory)) {
                for(var item:paths.sorted(java.util.Comparator.reverseOrder()).toList())Files.delete(item);
            }
        }
    }
}
