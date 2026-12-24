package fbsdb;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

/** Reading import files, without Oracle. */
public final class ImportChecks {
    public static void main(String[] args)throws Exception {
        Path folder=Files.createTempDirectory("fbsdb-import-");
        try{texts(folder);values();dates();}
        finally{try(var files=Files.list(folder)){for(var file:files.toList())Files.delete(file);}Files.delete(folder);}
        System.out.println("Passed import encodings, separators, quoting, type inference, numbers and Excel dates.");
    }
    private static void texts(Path folder)throws Exception {
        String text="a;b\r\n\"x;1\n\"\"q\"\"\";\r\n\r\nş;\"\"\r\n";
        for(var charset:List.of(StandardCharsets.UTF_8,StandardCharsets.UTF_16,Charset.forName("windows-1254"))) {
            Path file=folder.resolve(charset.name()+".csv");Files.write(file,text.getBytes(charset));
            require(ImportFile.charset(file,"auto").equals(charset),"charset "+charset);require(ImportFile.delimiter(file,charset)==';',"separator");
            try(var rows=ImportFile.csv(file,';',charset)) {
                require(Arrays.equals(rows.next(),new String[]{"a","b"}),"header");
                // An empty field is NULL; quotes make it an empty text.
                require(Arrays.equals(rows.next(),new String[]{"x;1\n\"q\"",null})&&rows.line()==2,"quoted value");
                require(Arrays.equals(rows.next(),new String[]{"ş",""})&&rows.line()==5,"line number after a line break in a value");
                require(rows.next()==null,"end");
            }
        }
        Path open=Files.writeString(folder.resolve("open.csv"),"a,b\n1,\"never closed");
        try(var rows=ImportFile.csv(open,',',StandardCharsets.UTF_8)){rows.next();boolean refused=false;try{rows.next();}catch(IOException e){refused=e.getMessage().contains("line 2");}require(refused,"unclosed quote");}
    }
    private static void values() {
        type("NUMBER",null,"1","-2.50",null);type("VARCHAR2",null,"007","12");type("VARCHAR2",null,"1","x");type("VARCHAR2",null,(String)null);
        type("DATE","YYYY-MM-DD","2024-01-31","2023-12-01");type("DATE","DD.MM.YYYY HH24:MI","31.01.2024 10:20");type("DATE","MM/DD/YYYY","01/31/2024");
        type("TIMESTAMP","YYYY-MM-DD\"T\"HH24:MI:SS.FF","2024-01-31T10:20:30.123");type("VARCHAR2",null,"31.01.2024","01.31.2024");
        require(TableImport.infer(List.of("1,5","2")).get("decimalComma").getAsBoolean(),"decimal comma");
        require(TableImport.number("1.234,5",true).compareTo(new BigDecimal("1234.5"))==0&&TableImport.number("1,234.5",false).compareTo(new BigDecimal("1234.5"))==0,"grouped numbers");
        for(var wrong:List.of("1.5","abc",""))try{TableImport.number(wrong,true);throw new AssertionError("accepted "+wrong);}catch(NumberFormatException expected){/* Refused. */}
    }
    private static void type(String type,String format,String... values) {
        var found=TableImport.infer(Arrays.asList(values));var mask=found.get("format");
        require(found.get("type").getAsString().equals(type)&&Objects.equals(mask.isJsonNull()?null:mask.getAsString(),format),Arrays.toString(values)+" "+found);
    }
    private static void dates() {
        require(ImportFile.date(new BigDecimal("45322"),false).equals("2024-01-31 00:00:00"),"1900 date system");require(ImportFile.date(new BigDecimal("1"),false).equals("1900-01-01 00:00:00"),"first day");
        require(ImportFile.date(new BigDecimal("45322.5"),false).equals("2024-01-31 12:00:00"),"time");require(ImportFile.date(new BigDecimal("43860"),true).equals("2024-01-31 00:00:00"),"1904 date system");
        require(ImportFile.dateFormat("dd/mm/yyyy")&&ImportFile.dateFormat("[h]:mm")&&!ImportFile.dateFormat("#,##0.00")&&!ImportFile.dateFormat("0 \"days\""),"date formats");
    }
    private static void require(boolean value,String name){if(!value)throw new AssertionError(name);}
}
