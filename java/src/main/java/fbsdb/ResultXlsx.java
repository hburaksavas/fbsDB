package fbsdb;

import com.google.gson.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.stream.*;
import static fbsdb.Contract.*;

/** Minimal XLSX: inline strings cannot become formulas; precise numbers and timestamps stay text. */
final class ResultXlsx {
    private static final String NS="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String REL="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    static long write(OutputStream output,JsonArray columns,JsonArray rows,ResultExport job,SqlTab tab,boolean metadata)throws Exception {
        if(rows.size()>1048575)throw new IOException("Excel supports at most 1,048,575 data rows per sheet. Export CSV instead.");
        try(var zip=new ZipOutputStream(output,StandardCharsets.UTF_8)) {
            entry(zip,"[Content_Types].xml","<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>"+(metadata?"<Override PartName=\"/xl/worksheets/sheet2.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>":"")+"</Types>");
            entry(zip,"_rels/.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\""+REL+"/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
            entry(zip,"xl/workbook.xml","<workbook xmlns=\""+NS+"\" xmlns:r=\""+REL+"\"><sheets><sheet name=\"Results\" sheetId=\"1\" r:id=\"rId1\"/>"+(metadata?"<sheet name=\"Metadata\" sheetId=\"2\" r:id=\"rId3\"/>":"")+"</sheets></workbook>");
            entry(zip,"xl/_rels/workbook.xml.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\""+REL+"/worksheet\" Target=\"worksheets/sheet1.xml\"/><Relationship Id=\"rId2\" Type=\""+REL+"/styles\" Target=\"styles.xml\"/>"+(metadata?"<Relationship Id=\"rId3\" Type=\""+REL+"/worksheet\" Target=\"worksheets/sheet2.xml\"/>":"")+"</Relationships>");
            entry(zip,"xl/styles.xml","<styleSheet xmlns=\""+NS+"\"><numFmts count=\"1\"><numFmt numFmtId=\"164\" formatCode=\"yyyy-mm-dd hh:mm:ss\"/></numFmts><fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts><fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border/></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs><cellXfs count=\"2\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/><xf numFmtId=\"164\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/></cellXfs></styleSheet>");
            var xml=sheet(zip,"xl/worksheets/sheet1.xml",true);var headers=new JsonArray();for(var value:columns)headers.add(text(value.getAsJsonObject(),"name",""));row(xml,1,headers,columns,job,tab,true);
            int index=1;for(var value:rows){job.check();row(xml,++index,value.getAsJsonArray(),columns,job,tab,false);}endSheet(zip,xml);
            if(metadata) {
                xml=sheet(zip,"xl/worksheets/sheet2.xml",false);var names=new JsonArray();for(String name:List.of("Position","Name","Type","Size","Precision","Scale","Nullable","Schema","Table","SourceColumn"))names.add(name);row(xml,1,names,new JsonArray(),job,tab,true);
                for(int i=0;i<columns.size();i++){var column=columns.get(i).getAsJsonObject();var values=new JsonArray();values.add(i+1);for(String name:List.of("name","type","size","precision","scale","nullable","sourceSchema","sourceTable","sourceColumn"))values.add(column.get(name));row(xml,i+2,values,new JsonArray(),job,tab,true);}endSheet(zip,xml);
            }
        }
        return rows.size();
    }
    private static void entry(ZipOutputStream zip,String path,String xml)throws IOException{zip.putNextEntry(new ZipEntry(path));zip.write(xml.getBytes(StandardCharsets.UTF_8));zip.closeEntry();}
    private static XMLStreamWriter sheet(ZipOutputStream zip,String path,boolean freeze)throws Exception {
        zip.putNextEntry(new ZipEntry(path));var xml=XMLOutputFactory.newFactory().createXMLStreamWriter(zip,"UTF-8");xml.writeStartDocument("UTF-8","1.0");xml.writeStartElement("worksheet");xml.writeDefaultNamespace(NS);
        if(freeze){xml.writeStartElement("sheetViews");xml.writeStartElement("sheetView");xml.writeAttribute("workbookViewId","0");xml.writeEmptyElement("pane");xml.writeAttribute("ySplit","1");xml.writeAttribute("topLeftCell","A2");xml.writeAttribute("state","frozen");xml.writeEndElement();xml.writeEndElement();}
        xml.writeStartElement("sheetData");return xml;
    }
    private static void endSheet(ZipOutputStream zip,XMLStreamWriter xml)throws Exception{xml.writeEndElement();xml.writeEndElement();xml.writeEndDocument();xml.flush();zip.closeEntry();}
    private static void row(XMLStreamWriter xml,int index,JsonArray row,JsonArray columns,ResultExport job,SqlTab tab,boolean header)throws Exception {
        job.check();xml.writeStartElement("row");xml.writeAttribute("r",String.valueOf(index));int count=header?row.size():columns.size();
        for(int i=0;i<count;i++){JsonElement value=i<row.size()?row.get(i):JsonNull.INSTANCE;if(value==null||value.isJsonNull())continue;String text=job.spreadsheetText(tab,value),type=header?"":text(columns.get(i).getAsJsonObject(),"type","");
            boolean numeric=!header&&type.matches("(?is).*(NUMBER|INT|DECIMAL|FLOAT|DOUBLE|REAL).*")&&numeric(text);Double date=!header&&type.matches("(?is).*(DATE|TIMESTAMP).*")&&!type.toUpperCase(Locale.ROOT).contains("TIME ZONE")?date(text):null;
            xml.writeStartElement("c");xml.writeAttribute("r",columnName(i)+index);
            if(date!=null){xml.writeAttribute("s","1");xml.writeStartElement("v");xml.writeCharacters(date.toString());xml.writeEndElement();}
            else if(numeric){xml.writeStartElement("v");xml.writeCharacters(text);xml.writeEndElement();}
            else{xml.writeAttribute("t","inlineStr");xml.writeStartElement("is");xml.writeStartElement("t");xml.writeAttribute("xml","http://www.w3.org/XML/1998/namespace","space","preserve");xml.writeCharacters(clean(text));xml.writeEndElement();xml.writeEndElement();}
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }
    private static boolean numeric(String text){if(text.chars().filter(Character::isDigit).count()>15)return false;try{var number=new BigDecimal(text);double value=number.doubleValue();return Double.isFinite(value)&&(value!=0||number.signum()==0);}catch(NumberFormatException e){return false;}}
    private static Double date(String text){try{if(text.matches(".*\\.\\d*[1-9].*"))return null;LocalDateTime date=text.length()==10?LocalDate.parse(text).atStartOfDay():LocalDateTime.parse(text.replace(' ','T'));if(date.isBefore(LocalDate.of(1900,3,1).atStartOfDay()))return null;return Duration.between(LocalDate.of(1899,12,30).atStartOfDay(),date).getSeconds()/86400d;}catch(java.time.DateTimeException e){return null;}}
    private static String clean(String text){var value=new StringBuilder();text.codePoints().filter(c->c==9||c==10||c==13||c>=0x20&&c<=0xd7ff||c>=0xe000&&c<=0xfffd||c>=0x10000&&c<=0x10ffff).forEach(value::appendCodePoint);return value.toString();}
    private static String columnName(int index){var name=new StringBuilder();for(index++;index>0;index=(index-1)/26)name.insert(0,(char)('A'+(index-1)%26));return name.toString();}
}
