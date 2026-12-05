// Renders the DyRTP vs BetterRTP chart without Python: `java scripts/comparison/RenderChart.java [project] [output.png]`.
// Reads the five final rows in docs/betterrtp-comparison.md and draws a 1600 px wide PNG plus an editable SVG.
// Default output: docs/images/DyRTP-vs-BetterRTP-en.png (the SVG is written next to the PNG with the same name).
// For a new run, update only the constants in the "EDIT FOR A NEW RUN" block.
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.regex.*;

public class RenderChart {
    // ---- EDIT FOR A NEW RUN --------------------------------------------------
    static final String DY="DyRTP 1.5.0",OTHER="BetterRTP 3.6.13",DATE="5 Dec 2026";
    static final String[] NOTES={
        "70 successful RTPs per plugin · basic check failures: DyRTP 0, BetterRTP 0 · 10–20 requests per scenario.",
        "Paper 26.1.2 · Java 25 · one client · restored world snapshot · queue and protection disabled · flat Overworld.",
        "Random destinations. Not CPU/RAM usage and not a general performance or safety guarantee. Method and p95 in the report."};
    static final String SITE="modrinth.com/plugin/dyrtp";
    // --------------------------------------------------------------------------

    static final int W=1600,M=104,SCALE_X=M+330,VALUE_ROOM=110,BAR_H=26,BAR_GAP=6,GROUP=112;
    static final double MAXIMUM=250.0,BAR_MAX=W-M-SCALE_X-VALUE_ROOM;
    static final Color BG=Color.WHITE,INK=new Color(0x16161a),MUTED=new Color(0x5f6368),FAINT=new Color(0x8a8d91),RULE=new Color(0xe6e6e9),
        ACCENT=new Color(0x248b46),GRAY=new Color(0xc4c4c8);
    static Graphics2D g;static final List<String> svg=new ArrayList<>();static Font regular,semibold,bold;

    static String hex(Color c){return String.format("#%06x",c.getRGB()&0xffffff);}
    static String escape(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");}
    static Font font(int weight,int size){return (weight>=700?bold:weight>=600?semibold:regular).deriveFont((float)size);}
    static int width(String value,int size,int weight){return g.getFontMetrics(font(weight,size)).stringWidth(value);}
    // y is the vertical centre of the text line.
    static int text(int x,int y,String value,int size,Color color,int weight,boolean right){
        Font f=font(weight,size);g.setFont(f);FontMetrics metrics=g.getFontMetrics();int w=metrics.stringWidth(value);
        int actual=right?x-w:x;if(actual<0||actual+w>W)throw new IllegalStateException("Text outside canvas: "+value);
        g.setColor(color);g.drawString(value,actual,y+(metrics.getAscent()-metrics.getDescent())/2);
        svg.add("<text x=\""+x+"\" y=\""+y+"\" fill=\""+hex(color)+"\" font-family=\"Segoe UI, Arial, sans-serif\" font-size=\""+size+"\" font-weight=\""+weight+"\" dominant-baseline=\"central\" text-anchor=\""+(right?"end":"start")+"\">"+escape(value)+"</text>");
        return w;
    }
    static void rect(double x,double y,double width,double height,double radius,Color color){
        g.setColor(color);g.fill(new RoundRectangle2D.Double(x,y,width,height,radius*2,radius*2));
        svg.add(String.format(Locale.ROOT,"<rect x=\"%.1f\" y=\"%.1f\" width=\"%.3f\" height=\"%.1f\" rx=\"%.1f\" fill=\"%s\"/>",x,y,width,height,radius,hex(color)));
    }

    public static void main(String[] args)throws Exception{
        Path project=Path.of(args.length>0?args[0]:".").toAbsolutePath();
        Path png=args.length>1?Path.of(args[1]).toAbsolutePath():project.resolve("docs/images/DyRTP-vs-BetterRTP-en.png");
        String report=Files.readString(project.resolve("docs/betterrtp-comparison.md"),StandardCharsets.UTF_8);
        Matcher m=Pattern.compile("^\\| (Overworld .*?|Nether .*?|End .*?) \\| (\\d+) \\| ([\\d.]+) / ([\\d.]+) \\| ([\\d.]+) / ([\\d.]+) \\|$",Pattern.MULTILINE).matcher(report.replace("\r\n","\n"));
        List<String[]> rows=new ArrayList<>();while(m.find())rows.add(new String[]{m.group(1),m.group(2),m.group(3),m.group(4),m.group(5),m.group(6)});
        if(rows.size()!=5)throw new IllegalStateException("Expected exactly five final-artifact scenarios, found "+rows.size());
        if(rows.stream().mapToInt(r->Integer.parseInt(r[1])).sum()!=70)throw new IllegalStateException("Expected 70 requests");
        long wins=rows.stream().filter(r->Double.parseDouble(r[2])<Double.parseDouble(r[4])).count();

        String fonts="C:/Windows/Fonts/";
        regular=Font.createFont(Font.TRUETYPE_FONT,new File(fonts+"segoeui.ttf"));
        semibold=Font.createFont(Font.TRUETYPE_FONT,new File(fonts+"seguisb.ttf"));
        bold=Font.createFont(Font.TRUETYPE_FONT,new File(fonts+"segoeuib.ttf"));

        int top=330,chartBottom=top+GROUP*rows.size()-(GROUP-2*BAR_H-BAR_GAP),H=chartBottom+250;
        BufferedImage image=new BufferedImage(W,H,BufferedImage.TYPE_INT_RGB);g=image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,RenderingHints.VALUE_STROKE_PURE);
        g.setColor(BG);g.fillRect(0,0,W,H);
        svg.add("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\""+W+"\" height=\""+H+"\" viewBox=\"0 0 "+W+" "+H+"\">");
        svg.add("<title>DyRTP versus BetterRTP: median command-to-teleport time</title>");
        svg.add("<desc>Five matched-setting samples on Paper 26.1.2. 70 successful requests per plugin. Lower is faster. One client; protection and queue disabled; not CPU or RAM usage.</desc>");
        svg.add("<rect width=\""+W+"\" height=\""+H+"\" fill=\""+hex(BG)+"\"/>");

        // Header: one message, what is measured, context.
        String title=wins==rows.size()?"DyRTP was faster in all "+rows.size()+" scenarios":"DyRTP was faster in "+wins+" of "+rows.size()+" scenarios";
        text(M,118,title,50,INK,600,false);
        text(M,184,"Median command-to-teleport time · lower is better",24,MUTED,400,false);
        text(M,222,DY+" vs "+OTHER+" · 70 RTPs each · "+DATE,19,FAINT,400,false);
        // Legend.
        int lx=SCALE_X;rect(lx,273,18,18,4,ACCENT);lx+=28+text(lx+28,282,DY.split(" ")[0],20,INK,600,false)+36;
        rect(lx,273,18,18,4,GRAY);text(lx+28,282,OTHER.split(" ")[0],20,INK,400,false);

        // Grouped horizontal bars on one shared 0-250 ms linear scale.
        rect(SCALE_X-1,top-14,2,chartBottom-top+28,0,RULE);
        for(int index=0;index<rows.size();index++){
            String[] row=rows.get(index);int y=top+index*GROUP;
            String name=row[0],pass="";
            for(String p:new String[]{" first pass"," second pass"})if(name.endsWith(p)){pass=p.trim();name=name.substring(0,name.length()-p.length());}
            name=name.replaceFirst(" "," · ");
            int mid=y+BAR_H+BAR_GAP/2;
            text(M,mid-14,name,22,INK,600,false);
            text(M,mid+16,(pass.isEmpty()?"":pass+" · ")+row[1]+" RTPs",17,FAINT,400,false);
            Object[][] bars={{0,Double.parseDouble(row[2]),ACCENT},{BAR_H+BAR_GAP,Double.parseDouble(row[4]),GRAY}};
            for(Object[] bar:bars){
                int offset=(Integer)bar[0];double value=(Double)bar[1];Color color=(Color)bar[2];
                if(value<0||value>MAXIMUM)throw new IllegalStateException("Value outside scale: "+value);
                double length=Math.max(BAR_MAX*value/MAXIMUM,5);
                rect(SCALE_X,y+offset,length,BAR_H,4,color);
                text((int)Math.round(SCALE_X+length+12),y+offset+BAR_H/2,String.format(Locale.ROOT,"%.2f ms",value),20,INK,color==ACCENT?700:400,false);
            }
        }

        // Footnote.
        int y=chartBottom+42;rect(M,y,W-2*M,1.5,0,RULE);
        for(int i=0;i<NOTES.length;i++)text(M,y+38+i*30,NOTES[i],17,MUTED,400,false);
        text(M,H-52,SITE,19,INK,600,false);

        svg.add("</svg>");g.dispose();
        Files.createDirectories(png.getParent());
        ImageIO.write(image,"png",png.toFile());
        Path svgPath=png.resolveSibling(png.getFileName().toString().replaceFirst("\\.png$","")+".svg");
        Files.writeString(svgPath,String.join("\n",svg),StandardCharsets.UTF_8);
        System.out.println("Rendered "+W+"x"+H+" PNG and SVG from five documented final measurement rows: "+png);
    }
}
