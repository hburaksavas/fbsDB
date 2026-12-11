package fbsdb;

import com.google.gson.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import static fbsdb.Contract.*;

/** Actual disk/ZIP checks of file integrity and precision, independent of Oracle and native pickers. */
public final class ExportChecks {
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static JsonObject request(String format,Object columns,Object rows){return object("format",format,"columns",columns,"rows",rows);}
    private static JsonObject run(SqlTab tab,JsonObject request,Path path){var reply=tab.export.execute(tab,request,()->path,ignored->{});reply.addProperty("requestId","fixture");Contract.reply(reply);return reply;}
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("fbsdb-export-");var tab=new SqlTab();var columns=List.of(object("name","Name","type","VARCHAR2"),object("name","Value","type","NUMBER"));
        var request=request("csv",columns,List.of(Arrays.asList("İstanbul, \"quoted\"\n😀",null),List.of("=1+1","9007199254740993")));
        Path csv=root.resolve("unicode.csv");require(run(tab,request,csv).get("success").getAsBoolean(),"CSV export succeeds");String text=Files.readString(csv);require(text.equals("\uFEFF\"Name\",\"Value\"\r\n\"İstanbul, \"\"quoted\"\"\n😀\",\"\"\r\n\"=1+1\",\"9007199254740993\"\r\n"),"CSV Unicode/BOM, quoting, NULL and precise digits");
        request=request("csv.gz",columns,List.of(List.of("compressed","7")));request.add("csvOptions",object("delimiter",";","newline","lf","quote","minimal","headers",false,"bom",false));Path compressed=root.resolve("result.csv.gz");require(run(tab,request,compressed).get("success").getAsBoolean(),"compressed CSV succeeds");try(var input=new GZIPInputStream(Files.newInputStream(compressed))){require(new String(input.readAllBytes(),StandardCharsets.UTF_8).equals("compressed;7\n"),"gzip contains configured CSV");}
        request=request("csv",columns,List.of(List.of("Türkçe","1")));request.add("csvOptions",object("encoding","utf-16","bom",true));Path utf16=root.resolve("utf16.csv");run(tab,request,utf16);byte[] bytes=Files.readAllBytes(utf16);require(bytes[0]==-1&&bytes[1]==-2&&new String(bytes,StandardCharsets.UTF_16LE).contains("Türkçe"),"UTF-16 little-endian BOM");
        Path preserved=root.resolve("preserved.csv");Files.writeString(preserved,"existing target");request=request("csv",columns,List.of(List.of("😀","1")));request.add("csvOptions",object("encoding","windows-1254"));require(!run(tab,request,preserved).get("success").getAsBoolean()&&Files.readString(preserved).equals("existing target"),"unmappable encoding never replaces target");
        var many=new JsonArray();for(int i=0;i<2000;i++)many.add(new Gson().toJsonTree(List.of("row",String.valueOf(i))));request=request("csv",columns,many);var cancelled=tab.export.execute(tab,request,()->preserved,event->tab.export.cancel(tab));require(cancelled.get("cancelled").getAsBoolean()&&Files.readString(preserved).equals("existing target"),"cancellation preserves target");
        var interrupted=tab.export.execute(tab,request,()->preserved,event->{throw new UncheckedIOException(new IOException("Fixture transport disconnected"));});require(!interrupted.get("success").getAsBoolean()&&Files.readString(preserved).equals("existing target"),"lost progress transport does not publish a partial export");
        require(run(tab,request("csv",columns,List.of()),null).get("cancelled").getAsBoolean(),"cancelled picker creates no file");
        var xcols=List.of(object("name","Text","type","VARCHAR2"),object("name","Exact","type","NUMBER"),object("name","Small","type","NUMBER"),object("name","Date","type","DATE"),object("name","Precise","type","TIMESTAMP"));
        var xrows=List.of(List.of("=SUM(A1) 😀\u0001","9007199254740993","42","2026-12-04T12:30:00","2026-12-04T12:30:00.123456789"));request=request("xlsx",xcols,xrows);request.addProperty("includeMetadata",true);Path xlsx=root.resolve("result.xlsx");require(run(tab,request,xlsx).get("success").getAsBoolean(),"XLSX export succeeds");
        try(var zip=new ZipFile(xlsx.toFile())) {
            var sheet=xml(zip,"xl/worksheets/sheet1.xml");require(cell(sheet,"A2").getAttribute("t").equals("inlineStr")&&cell(sheet,"A2").getTextContent().equals("=SUM(A1) 😀"),"formula-looking strings stay text; Unicode survives; invalid XML characters removed");
            require(cell(sheet,"B2").getAttribute("t").equals("inlineStr")&&cell(sheet,"B2").getTextContent().equals("9007199254740993"),"large numeric identifiers stay exact text");require(cell(sheet,"C2").getElementsByTagNameNS("*","v").getLength()==1,"small numeric value stays numeric");require(cell(sheet,"D2").getAttribute("s").equals("1"),"plain date uses Excel date style");require(cell(sheet,"E2").getAttribute("t").equals("inlineStr"),"fractional timestamp precision preserved");require(xml(zip,"xl/worksheets/sheet2.xml").getElementsByTagNameNS("*","row").getLength()==6,"metadata worksheet contains every column");
            var entries=zip.entries();while(entries.hasMoreElements()){var entry=entries.nextElement();if(entry.getName().endsWith(".xml")||entry.getName().endsWith(".rels"))xml(zip,entry.getName());}
        }
        Files.writeString(preserved,"existing target");request=request("xlsx",List.of(object("name","long","type","VARCHAR2")),List.of(List.of("x".repeat(32768))));require(!run(tab,request,preserved).get("success").getAsBoolean()&&Files.readString(preserved).equals("existing target"),"oversized Excel cell refuses export without silent truncation");
        try(var paths=Files.list(root)){require(paths.noneMatch(path->path.toString().endsWith(".partial")),"failure and cancellation remove partial files");}
        System.out.println("Passed real CSV/gzip/UTF-16, encoding failure/cancellation target preservation, XLSX ZIP/XML/formula safety/numeric precision/date/metadata and cell-limit checks.");
    }
    private static Document xml(ZipFile zip,String path)throws Exception {var factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD","");factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema","");try(var input=zip.getInputStream(zip.getEntry(path))){return factory.newDocumentBuilder().parse(input);}}
    private static Element cell(Document sheet,String reference){var nodes=sheet.getElementsByTagNameNS("*","c");for(int i=0;i<nodes.getLength();i++){var element=(Element)nodes.item(i);if(element.getAttribute("r").equals(reference))return element;}throw new AssertionError("Missing cell "+reference);}
}
