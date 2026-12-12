package fbsdb;

import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;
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
    public static void main(String[] args)throws Exception {
        var display=new Display();
        var directory=Files.createTempDirectory("fbsdb-swt-name-");
        try {
            var owner=new Shell(display);
            for(String action:List.of("cancel","close","blank","oracle-package","migrations")) {
                var result=new CompletableFuture<String>();
                var dialog=WindowsDesktop.openWorkspaceName(owner,result);
                require(dialog.isVisible()&&dialog.getParent()==owner,"visible owned dialog");
                var input=control(dialog,Text.class,null);
                var hint=java.util.Arrays.stream(dialog.getChildren()).filter(c->c instanceof Label&&(c.getStyle()&SWT.WRAP)!=0)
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
                var target=directory.resolve(result.join());
                WorkspaceTemplates.create(target,action,new com.google.gson.JsonObject());
                require(Files.isDirectory(target),"template directory");
                require(Files.exists(target.resolve("packages/example_api.pks"))==action.equals("oracle-package"),"package draft");
                require(Files.exists(target.resolve("migrations/V001__initial.sql"))==action.equals("migrations"),"migration draft");
            }
            System.out.println("Passed SWT workspace name validation, cancel, close and Unicode template checks.");
        } finally {
            display.dispose();
            try(var paths=Files.walk(directory)) {
                for(var item:paths.sorted(java.util.Comparator.reverseOrder()).toList())Files.delete(item);
            }
        }
    }
}
