package fbsdb;

import com.sun.jna.platform.win32.WinDef.*;
import java.nio.file.*;
import java.util.zip.ZipFile;
import static fbsdb.PackagedTemplateDialogs.*;

/** Only target the isolated desktop process and its newly allocated output directory. */
public final class PackagedSavePicker {
    public static void main(String[] args)throws Exception {
        int pid=Integer.parseInt(args[0]);
        Path directory=Path.of(args[1]).toRealPath();
        Path root=Path.of(".artifacts").toRealPath();
        if(!java.util.Set.of(root.resolve("java-export-picker"),root.resolve("java-desktop")).contains(directory.getParent())||
            !directory.getFileName().toString().matches("[0-9a-f]{32}"))
            throw new AssertionError("Unexpected test output directory");
        Path target=directory.resolve(args[2]).normalize();
        if(!directory.equals(target.getParent()))throw new AssertionError("Invalid fixture filename");
        if(args[3].equals("verify-xlsx")){
            try(var zip=new ZipFile(target.toFile())){
                var entry=zip.getEntry("xl/worksheets/sheet1.xml");
                var factory=javax.xml.parsers.DocumentBuilderFactory.newInstance();
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
                var doc=factory.newDocumentBuilder().parse(zip.getInputStream(entry));
                var cells=doc.getElementsByTagName("c");
                if(cells.getLength()!=4||!cells.item(2).getTextContent().equals("İstanbul, \"quoted\" 😀")||
                    !cells.item(3).getTextContent().equals("9007199254740993")||
                    !"inlineStr".equals(((org.w3c.dom.Element)cells.item(3)).getAttribute("t")))
                    throw new AssertionError("Unexpected Excel text or numeric precision");
            }
            return;
        }
        String title=args[4],suggestion=args[5];
        HWND picker=find(pid,null,w->kind(w).equals("#32770")&&text(w).equals(title));
        HWND input=find(pid,picker,w->kind(w).equalsIgnoreCase("Edit")&&api.IsWindowEnabled(w)&&text(w).equals(suggestion));
        boolean cancel=args[3].equals("cancel");
        if(args[3].equals("save")&&Files.exists(target,LinkOption.NOFOLLOW_LINKS))throw new AssertionError("Expected a new file");
        fill(input,target.toString());
        api.PostMessage(picker,0x111,new WPARAM(cancel?2:1),new LPARAM(0));
    }
}
