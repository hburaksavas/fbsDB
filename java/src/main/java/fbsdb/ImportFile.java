package fbsdb;

import java.io.*;
import java.math.BigDecimal;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.stream.*;

/** Streams the rows of a CSV or XLSX file as text. A null cell is an empty one. */
final class ImportFile {
    interface Rows extends AutoCloseable {String[] next()throws IOException;long line();@Override void close()throws IOException;}
    record Options(String sheet,String delimiter,String encoding){}
    private static final int MAX_CELL=16*1024*1024,MAX_COLUMNS=16384;
    static boolean spreadsheet(Path file){return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xlsx");}

    // ---- Delimited text ----

    static Charset charset(Path file,String wanted)throws IOException {
        if(!wanted.equals("auto"))return switch(wanted) {
            case "utf-8" -> StandardCharsets.UTF_8;case "utf-16" -> StandardCharsets.UTF_16;
            case "windows-1254","windows-1252","iso-8859-9" -> Charset.forName(wanted);
            default -> throw new IOException("Unsupported text encoding.");
        };
        byte[] head;try(var input=Files.newInputStream(file)){head=input.readNBytes(4*1024*1024);}
        if(head.length>1&&(head[0]==(byte)0xff&&head[1]==(byte)0xfe||head[0]==(byte)0xfe&&head[1]==(byte)0xff))return StandardCharsets.UTF_16;
        // The last character may be cut in half by the limit, which is not an error while more input may follow.
        var result=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(head),CharBuffer.allocate(head.length+1),head.length<4*1024*1024);
        return result.isError()?Charset.forName("windows-1254"):StandardCharsets.UTF_8;
    }
    static char delimiter(Path file,Charset charset)throws IOException {
        var counts=new LinkedHashMap<Character,Integer>();for(char c:new char[]{',',';','\t','|'})counts.put(c,0);
        try(var reader=text(file,charset)) {
            boolean quoted=false;int rows=0;
            for(int i=0,c;i<200_000&&rows<20&&(c=reader.read())>=0;i++) {
                if(c=='"')quoted=!quoted;else if(!quoted){if(c=='\n')rows++;counts.computeIfPresent((char)c,(key,count)->count+1);}
            }
        }
        return counts.entrySet().stream().max(Map.Entry.comparingByValue()).filter(e->e.getValue()>0).map(Map.Entry::getKey).orElse(',');
    }
    private static BufferedReader text(Path file,Charset charset)throws IOException {
        var reader=new BufferedReader(new InputStreamReader(Files.newInputStream(file),charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)),1<<16);
        reader.mark(1);if(reader.read()!='\uFEFF')reader.reset();return reader;
    }
    static Rows csv(Path file,char delimiter,Charset charset)throws IOException {
        var reader=text(file,charset);
        return new Rows() {
            long line=1,start=1;int peeked=-2;
            int read()throws IOException {
                if(peeked!=-2){int c=peeked;peeked=-2;return c;}
                try{return reader.read();}catch(CharacterCodingException e){throw new IOException("Line "+line+" is not valid "+charset.name()+" text. Choose another encoding.");}
            }
            int peek()throws IOException{if(peeked==-2)peeked=read();return peeked;}
            @Override public String[] next()throws IOException {
                while(true) {
                    start=line;var row=new ArrayList<String>();var field=new StringBuilder();boolean quoted=false,wasQuoted=false;int c;
                    if(peek()<0)return null;
                    while(true) {
                        c=read();
                        if(quoted) {
                            if(c<0)throw new IOException("The quoted value that starts in the row of line "+start+" never ends.");
                            if(c=='"'){if(peek()=='"'){read();field.append('"');}else quoted=false;}
                            else{if(c=='\n')line++;field.append((char)c);}
                        }else if(c=='"'&&field.isEmpty()&&!wasQuoted){quoted=true;wasQuoted=true;}
                        else if(c==delimiter||c<0||c=='\n'||c=='\r') {
                            row.add(field.isEmpty()&&!wasQuoted?null:field.toString());field.setLength(0);wasQuoted=false;
                            if(row.size()>MAX_COLUMNS)throw new IOException("Line "+start+" has too many columns.");
                            if(c!=delimiter){if(c=='\r'&&peek()=='\n')read();if(c>=0)line++;break;}
                        }else field.append((char)c);
                        if(field.length()>MAX_CELL)throw new IOException("A value in the row of line "+start+" is larger than 16 million characters.");
                    }
                    if(row.size()==1&&row.getFirst()==null)continue;
                    return row.toArray(String[]::new);
                }
            }
            @Override public long line(){return start;}
            @Override public void close()throws IOException{reader.close();}
        };
    }

    // ---- Excel workbooks ----

    private static XMLStreamReader xml(InputStream input)throws XMLStreamException {
        var factory=XMLInputFactory.newFactory();factory.setProperty(XMLInputFactory.SUPPORT_DTD,false);factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);factory.setProperty(XMLInputFactory.IS_COALESCING,true);
        return factory.createXMLStreamReader(input);
    }
    private static InputStream entry(ZipFile zip,String name)throws IOException {
        var entry=zip.getEntry(name);if(entry==null)throw new IOException("The workbook has no "+name+".");return new BufferedInputStream(zip.getInputStream(entry));
    }
    private static String attribute(XMLStreamReader xml,String name) {
        for(int i=0;i<xml.getAttributeCount();i++)if(xml.getAttributeLocalName(i).equals(name))return xml.getAttributeValue(i);return null;
    }
    private interface Element {void at(XMLStreamReader xml)throws XMLStreamException,IOException;}
    private static void elements(ZipFile zip,String name,Element visit)throws IOException {
        try(var input=entry(zip,name)){var xml=xml(input);while(xml.hasNext())if(xml.next()==XMLStreamConstants.START_ELEMENT)visit.at(xml);}
        catch(XMLStreamException e){throw new IOException("The workbook part "+name+" is damaged.",e);}
    }
    private record Book(LinkedHashMap<String,String> sheets,boolean date1904){}
    private static Book book(ZipFile zip)throws IOException {
        var ids=new LinkedHashMap<String,String>();boolean[] old={false};
        elements(zip,"xl/workbook.xml",xml->{
            if(xml.getLocalName().equals("sheet"))ids.put(attribute(xml,"name"),attribute(xml,"id"));
            else if(xml.getLocalName().equals("workbookPr"))old[0]=Set.of("1","true").contains(Objects.toString(attribute(xml,"date1904"),""));
        });
        var targets=new HashMap<String,String>();
        elements(zip,"xl/_rels/workbook.xml.rels",xml->{if(xml.getLocalName().equals("Relationship"))targets.put(attribute(xml,"Id"),attribute(xml,"Target"));});
        var sheets=new LinkedHashMap<String,String>();
        ids.forEach((name,id)->{String target=targets.get(id);if(target!=null){target=target.startsWith("/")?target.substring(1):"xl/"+target;if(target.contains("worksheets/"))sheets.put(name,target);}});
        if(sheets.isEmpty())throw new IOException("The workbook has no worksheet.");return new Book(sheets,old[0]);
    }
    static List<String> sheets(Path file)throws IOException{try(var zip=new ZipFile(file.toFile())){return List.copyOf(book(zip).sheets.keySet());}}
    /** Which cell styles show a number as a date: the built-in date formats, or a custom one with date letters. */
    private static List<Boolean> dateStyles(ZipFile zip)throws IOException {
        var styles=new ArrayList<Boolean>();if(zip.getEntry("xl/styles.xml")==null)return styles;
        var custom=new HashMap<Integer,Boolean>();boolean[] inCells={false};
        elements(zip,"xl/styles.xml",xml->{
            switch(xml.getLocalName()) {
                case "numFmt" -> custom.put(Integer.valueOf(attribute(xml,"numFmtId")),dateFormat(Objects.toString(attribute(xml,"formatCode"),"")));
                case "cellStyleXfs","cellStyles","dxfs" -> inCells[0]=false;
                case "cellXfs" -> inCells[0]=true;
                case "xf" -> {if(inCells[0]){int id=Integer.parseInt(Objects.toString(attribute(xml,"numFmtId"),"0"));styles.add(custom.getOrDefault(id,id>=14&&id<=22||id>=27&&id<=36||id>=45&&id<=47||id>=50&&id<=58));}}
                default -> {}
            }
        });
        return styles;
    }
    static boolean dateFormat(String code){return code.replaceAll("\"[^\"]*\"|\\\\.|\\[(?!h+\\]|m+\\]|s+\\])[^\\]]*\\]","").matches("(?is).*[ymdhs].*");}
    static String date(BigDecimal serial,boolean date1904) {
        double days=serial.doubleValue();if(days<0||days>=2958466)return serial.toPlainString();
        // Excel counts a 29 February 1900 that never existed, so earlier dates are one day off.
        var base=date1904?LocalDate.of(1904,1,1):LocalDate.of(1899,12,days<60?31:30);
        long seconds=Math.round((days-Math.floor(days))*86400);
        var value=base.plusDays((long)Math.floor(days)).atStartOfDay().plusSeconds(seconds);
        return value.toLocalDate()+(seconds==0?" 00:00:00":" "+value.toLocalTime().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")));
    }
    private static int column(String reference) {
        int column=0;for(int i=0;i<reference.length()&&Character.isLetter(reference.charAt(i));i++)column=column*26+Character.toUpperCase(reference.charAt(i))-'A'+1;return column-1;
    }
    static Rows xlsx(Path file,String wanted)throws IOException {
        var zip=new ZipFile(file.toFile());
        try {
            var book=book(zip);String part=wanted==null||wanted.isBlank()?book.sheets.values().iterator().next():book.sheets.get(wanted);
            if(part==null)throw new IOException("The workbook has no worksheet named "+wanted+".");
            var dates=dateStyles(zip);var shared=new ArrayList<String>();long[] size={0};
            if(zip.getEntry("xl/sharedStrings.xml")!=null)try(var input=entry(zip,"xl/sharedStrings.xml")) {
                var xml=xml(input);while(xml.hasNext())if(xml.next()==XMLStreamConstants.START_ELEMENT&&xml.getLocalName().equals("si")) {
                    String text=richText(xml,"si");size[0]+=text.length();if(size[0]>256L*1024*1024)throw new IOException("The workbook holds more text than this import can read. Save it as CSV.");shared.add(text);
                }
            }
            var input=entry(zip,part);var xml=xml(input);
            return new Rows() {
                long line=0;
                @Override public String[] next()throws IOException {
                    try {
                        while(xml.hasNext()) {
                            if(xml.next()!=XMLStreamConstants.START_ELEMENT||!xml.getLocalName().equals("row"))continue;
                            String number=attribute(xml,"r");line=number==null?line+1:Long.parseLong(number);
                            var cells=new ArrayList<String>();boolean any=false;
                            while(!(xml.next()==XMLStreamConstants.END_ELEMENT&&xml.getLocalName().equals("row"))) {
                                if(!xml.isStartElement()||!xml.getLocalName().equals("c"))continue;
                                String reference=attribute(xml,"r");int index=reference==null?cells.size():column(reference);
                                if(index<0||index>=MAX_COLUMNS)throw new IOException("Row "+line+" has an invalid cell address.");
                                while(cells.size()<=index)cells.add(null);
                                String value=cell();if(value!=null&&!value.isEmpty()){cells.set(index,value);any=true;}
                            }
                            if(any)return cells.toArray(String[]::new);
                        }
                        return null;
                    }catch(XMLStreamException|NumberFormatException e){throw new IOException("The worksheet is damaged near row "+line+".",e);}
                }
                private String cell()throws XMLStreamException,IOException {
                    String type=Objects.toString(attribute(xml,"t"),"n"),style=attribute(xml,"s"),value=null;
                    while(!(xml.next()==XMLStreamConstants.END_ELEMENT&&xml.getLocalName().equals("c"))) {
                        if(!xml.isStartElement())continue;
                        if(xml.getLocalName().equals("v"))value=xml.getElementText();
                        else if(xml.getLocalName().equals("is"))value=richText(xml,"is");
                    }
                    if(value==null)return null;
                    return switch(type) {
                        case "s" -> {int index=Integer.parseInt(value.strip());if(index<0||index>=shared.size())throw new IOException("Row "+line+" refers to missing text.");yield shared.get(index);}
                        case "b" -> value.equals("1")?"TRUE":"FALSE";
                        case "e" -> throw new IOException("Row "+line+" holds the Excel error "+value+". Correct the workbook first.");
                        case "n" -> {var serial=new BigDecimal(value.strip());int index=style==null?0:Integer.parseInt(style);yield index<dates.size()&&dates.get(index)?date(serial,book.date1904):serial.toPlainString();}
                        default -> value;
                    };
                }
                @Override public long line(){return line;}
                @Override public void close()throws IOException{input.close();zip.close();}
            };
        }catch(XMLStreamException e){zip.close();throw new IOException("The workbook is damaged.",e);}
        catch(IOException|RuntimeException e){zip.close();throw e;}
    }
    /** Joins the runs of a text; phonetic hints are not part of it. */
    private static String richText(XMLStreamReader xml,String end)throws XMLStreamException {
        var text=new StringBuilder();int phonetic=0;
        while(true) {
            int event=xml.next();
            if(event==XMLStreamConstants.START_ELEMENT){if(xml.getLocalName().equals("rPh"))phonetic++;else if(xml.getLocalName().equals("t")){String part=xml.getElementText();if(phonetic==0)text.append(part);}}
            else if(event==XMLStreamConstants.END_ELEMENT){if(xml.getLocalName().equals("rPh"))phonetic--;else if(xml.getLocalName().equals(end))return text.toString();}
        }
    }
}
