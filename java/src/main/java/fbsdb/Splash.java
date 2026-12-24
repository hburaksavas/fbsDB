package fbsdb;

import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.*;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/**
 * The startup window: a borderless 640 x 400 card with the real startup steps. It is drawn natively so it can appear before WebView2 starts,
 * and stays until the workbench can be shown as finished. All sizes are in SWT points, so Windows scaling applies.
 */
final class Splash {
    private static final int WIDTH=640,HEIGHT=400,LEFT=38,RIGHT=602;
    private static final String[] STEPS={"Reading workspace settings","Loading saved connections","Starting SQL editor","Preparing Oracle driver"};
    private static final String[] STATUS={"Reading workspace settings…","Loading saved connections…","Starting SQL editor…","Preparing Oracle driver…","Workspace ready"};
    private static final int[] PERCENT={10,30,64,88,100};

    private final Display display;
    private final Shell shell;
    private final Color background,input,line,foreground,muted,accent,onAccent;
    private final Font title,text,textBold,check,code;
    private final Image logo;
    private final String version;
    private final boolean animated;
    private final long opened=System.nanoTime();
    private int step;
    private String status=STATUS[0];

    Splash(Display display,JsonObject tokens,String version,Runnable closedByUser) {
        this.display=display;this.version=version;
        background=color(tokens,"--bg");input=color(tokens,"--input");line=color(tokens,"--line");foreground=color(tokens,"--foreground");
        muted=color(tokens,"--muted");accent=color(tokens,"--accent");onAccent=color(tokens,"--on-accent");
        shell=new Shell(display,SWT.NO_TRIM|SWT.DOUBLE_BUFFERED);
        String mono=display.getFontList("Cascadia Code",true).length>0?"Cascadia Code":"Consolas";
        title=font("Segoe UI Semibold",18,SWT.NORMAL);text=font("Segoe UI",11,SWT.NORMAL);textBold=font("Segoe UI Semibold",11,SWT.NORMAL);
        check=font("Segoe UI Symbol",11,SWT.BOLD);code=font(mono,11,SWT.NORMAL);
        logo=logo();
        animated=animationsEnabled();
        shell.setText("fbsDB");
        shell.setBackground(background);
        WindowsDesktop.setWindowIcons(shell);
        var area=display.getPrimaryMonitor().getClientArea();
        shell.setBounds(area.x+Math.max(0,(area.width-WIDTH)/2),area.y+Math.max(0,(area.height-HEIGHT)/2),WIDTH,HEIGHT);
        shell.addListener(SWT.Paint,event->paint(event.gc));
        shell.addListener(SWT.Close,event->closedByUser.run());
        shell.addListener(SWT.Dispose,event->{
            for(var font:new Font[]{title,text,textBold,check,code})font.dispose();
            if(logo!=null)logo.dispose();
        });
    }
    void open() {
        shell.open();
        shell.update();
        if(animated)display.timerExec(33,new Runnable(){
            @Override public void run(){if(!shell.isDisposed()){shell.redraw();display.timerExec(33,this);}}
        });
    }
    /** Marks every step before this one as done; 4 means all of them. Callable from any thread. */
    void step(int value){show(value,STATUS[value]);}
    void status(String value){show(-1,value);}
    private void show(int value,String message) {
        if(display.isDisposed())return;
        display.asyncExec(()->{
            if(shell.isDisposed())return;
            if(value>=0)step=value;
            status=message;
            shell.redraw();shell.update();
        });
    }
    /** Waits on the UI thread while the window keeps painting. Returns null when the user closed it meanwhile. */
    <T> T await(CompletableFuture<T> work) throws Exception {
        work.whenComplete((result,error)->{if(!display.isDisposed())display.wake();});
        while(!work.isDone()&&!shell.isDisposed())if(!display.readAndDispatch())display.sleep();
        if(shell.isDisposed())return null;
        try{return work.get();}
        catch(ExecutionException error){throw error.getCause() instanceof Exception cause?cause:error;}
    }
    boolean isDisposed(){return shell.isDisposed();}
    void dispose(){if(!shell.isDisposed())shell.dispose();}

    private void paint(GC gc) {
        double seconds=(System.nanoTime()-opened)/1e9;
        gc.setAntialias(SWT.ON);gc.setTextAntialias(SWT.ON);gc.setInterpolation(SWT.HIGH);
        gc.setBackground(background);gc.fillRectangle(0,0,WIDTH,HEIGHT);
        gc.setLineWidth(1);
        gc.setForeground(line);gc.drawRoundRectangle(0,0,WIDTH-1,HEIGHT-1,14,14);
        paintBrand(gc,animated?(int)(255*Math.min(1,seconds/.45)):255);
        for(int index=0;index<STEPS.length;index++)paintStep(gc,index,152+index*35,seconds);
        // Breathes between 40 and 85 percent, 1.6 s each way.
        paintDatabase(gc,animated?(int)(255*(.40+.45*(1-Math.cos(Math.PI*seconds/1.6))/2)):184);
        gc.setForeground(accent);gc.setFont(code);
        gc.drawText(status,LEFT,334,true);
        String percent=PERCENT[step]+"%";
        gc.drawText(percent,RIGHT-gc.textExtent(percent).x,334,true);
        gc.setBackground(accent);
        gc.fillRectangle(LEFT,361,RIGHT-LEFT,1);
        gc.fillRoundRectangle(LEFT,360,(RIGHT-LEFT)*PERCENT[step]/100,4,4,4);
    }
    private void paintBrand(GC gc,int alpha) {
        gc.setAlpha(alpha);
        gc.setBackground(input);gc.fillRoundRectangle(LEFT,34,48,48,24,24);
        gc.setForeground(accent);gc.drawRoundRectangle(LEFT,34,47,47,24,24);
        if(logo!=null){var size=logo.getBounds();gc.drawImage(logo,0,0,size.width,size.height,LEFT+7,41,34,34);}
        gc.setFont(title);
        gc.setForeground(foreground);gc.drawText("fbs",100,36,true);
        int prefix=gc.textExtent("fbs").x;
        gc.setForeground(accent);gc.drawText("DB",100+prefix,36,true);
        gc.setFont(text);
        gc.setForeground(muted);gc.drawText("Oracle SQL workbench",100,62,true);
        gc.setFont(code);
        String label="v "+version;
        var extent=gc.textExtent(label);
        int width=extent.x+22,height=extent.y+10,top=31+(54-height)/2;
        gc.setBackground(input);gc.fillRoundRectangle(RIGHT-width,top,width,height,24,24);
        gc.setForeground(line);gc.drawRoundRectangle(RIGHT-width,top,width-1,height-1,24,24);
        gc.setForeground(muted);gc.drawText(label,RIGHT-width+11,top+5,true);
        gc.setAlpha(255);
    }
    private void paintStep(GC gc,int index,int top,double seconds) {
        boolean done=index<step,running=index==step;
        if(done){
            gc.setBackground(accent);gc.fillOval(LEFT+1,top+1,18,18);
            gc.setFont(check);gc.setForeground(onAccent);
            var size=gc.textExtent("✓");gc.drawText("✓",LEFT+10-size.x/2,top+10-size.y/2,true);
        }else if(running){
            gc.setForeground(accent);gc.setLineWidth(2);
            int turn=animated?(int)(seconds*360)%360:0;
            gc.drawArc(LEFT+2,top+2,15,15,90-turn,-250);
            gc.setLineWidth(1);
        }else{gc.setForeground(line);gc.drawOval(LEFT+1,top+1,17,17);}
        gc.setFont(running?textBold:text);gc.setForeground(running?foreground:muted);
        gc.drawText(STEPS[index],68,top+10-gc.textExtent(STEPS[index]).y/2,true);
        if(!done&&!running)return;
        String state=done?"DONE":"RUNNING";
        gc.setFont(code);gc.setForeground(accent);
        int advance=gc.textExtent("M").x+1,x=363-advance*state.length()+1,y=top+8-gc.textExtent(state).y/2;
        for(int at=0;at<state.length();at++)gc.drawText(state.substring(at,at+1),x+at*advance,y,true);
    }
    private void paintDatabase(GC gc,int alpha) {
        int x=RIGHT-188,y=98;
        gc.setAlpha(alpha);gc.setForeground(accent);
        gc.drawRoundRectangle(x,y,187,231,92,92);
        for(int top:new int[]{0,54,112,164})gc.drawOval(x,y+top,187,67);
        gc.setAlpha(255);
    }
    private Font font(String name,int pixels,int style) {
        var data=new FontData(name,1,style);
        data.height=pixels*.75f;
        return new Font(display,data);
    }
    private static Color color(JsonObject tokens,String key) {
        int rgb=Integer.decode(tokens.get(key).getAsString());
        return new Color(rgb>>16,rgb>>8&255,rgb&255);
    }
    private Image logo() {
        try(var stream=Splash.class.getResourceAsStream("/AppIcon.png")){return stream==null?null:new Image(display,stream);}
        catch(java.io.IOException|org.eclipse.swt.SWTException error){return null;}
    }
    /** Windows Settings → Accessibility → Visual effects → Animation effects. */
    private static boolean animationsEnabled() {
        try{
            var value=new com.sun.jna.ptr.IntByReference(1);
            com.sun.jna.Function.getFunction("user32","SystemParametersInfoW",com.sun.jna.Function.ALT_CONVENTION).invokeInt(new Object[]{0x1042,0,value,0});
            return value.getValue()!=0;
        }catch(RuntimeException|LinkageError error){return true;}
    }
}
