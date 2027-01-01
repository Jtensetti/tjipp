package se.folkidentitet.tjipp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.jmrtd.lds.icao.MRZInfo;

/**
 * Local OCR-B input aid. Scan one horizontal MRZ band, classify isolated glyphs and
 * require all four check digits. Only the access fields survive a successful frame.
 * The authenticated chip, never this scan, is the source of the identity.
 */
final class DocumentScan {
    record Fields(String number, String birth, String expiry) {}
    private record Glyph(int left, int top, int right, int bottom) {
        int center() { return (top+bottom)/2; }
        int height() { return bottom-top+1; }
    }

    private static final String ALPHABET="0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ<";
    // Normalised OCR-B silhouettes (12 x 16). Attribution and provenance in android/README.md.
    private static final long[][] SHAPES = {
        {0x7e07e0670e7fe1f8L,0x07c03c03c03c07c0L,0x1f83fc70e606e07cL}, // 0
        {0x0f0ff3fff8ff0f80L,0x00f00f00f00f00f0L,0xf00f00f00f00f00fL}, // 1
        {0x0e00e007073fe1fcL,0x1c0781f03c0700e0L,0xffefff00700600e0L}, // 2
        {0x01e03c07007ff7ffL,0x00e007003f01f80fL,0x0fe3ff782e00e00eL}, // 3
        {0x80380700700e0060L,0xff38738e18c01c01L,0x180380380380ffffL}, // 4
        {0xe00600e00effeffeL,0x00e00f007803fe07L,0x03f1ff3e0700e00eL}, // 5
        {0xc03c0780f01e0180L,0x03e037073fe1fe01L,0x1f83fe70fe07e03eL}, // 6
        {0x0380700e00ffffffL,0x380300700e01c03cL,0x0180180180180380L}, // 7
        {0xe70660670e3fe1f8L,0x0770e3de1f81fc39L,0x1f87fe707e03e03eL}, // 8
        {0x3e03e0770e3fe1f8L,0x803fc7fe707e03e0L,0x0180380700e01c03L}, // 9
        {0x81b81f81f00f00f0L,0xfe3fc30c39c39c19L,0xc03e07e0760660e7L}, // A
        {0x3e03e037833ff1ffL,0x03e037ff7ff703e0L,0x1ff7ff703e03c03cL}, // B
        {0x700ee0ef3c7f83f0L,0x0700700700700700L,0x3f07fcf3ce0e00e0L}, // C
        {0x77073c71ff0ff03eL,0x07e07e07e07e0770L,0x07f1ff3e7787707eL}, // D
        {0x7007007007ffffffL,0x070073ff7ff3ff00L,0xffffff0070070070L}, // E
        {0x7007007007ffffffL,0x070071ff3ff1ff00L,0x0070070070070070L}, // F
        {0x700640ef1c7fc3f0L,0x06d87fe77c700700L,0x3f0ff8f3cc0ec06cL}, // G
        {0x7e07e07e07e07e07L,0x07e07ffffffe07e0L,0xe07e07e07e07e07eL}, // H
        {0x00600600607fe7feL,0x6006006006006006L,0xffffff0600600600L}, // I
        {0x0e00e00e00e00e00L,0x06e00e00e00e00e0L,0x1f87fef1ee07e07eL}, // J
        {0x70e71c7387707603L,0xf707f03f01f03f07L,0xe03f077873c71e70L}, // K
        {0x7007007007007003L,0x0700700700700700L,0xffffff0070070070L}, // L
        {0xbd9bf9bf9ff0ff0fL,0x63ce3cf3cf3dfbdfL,0xc03c03c03c03c03cL}, // M
        {0xfe1fe1fe0fe0f407L,0xc7ee7ee7e77e77e3L,0xe03f07f07f87fc7fL}, // N
        {0x760770e39e1fc0f8L,0x07e03e03e03e03e0L,0x0f81fc39c70e6076L}, // O
        {0x7e07e077077ff1ffL,0x070071ff7ff607e0L,0x0070070070070070L}, // P
        {0x37073073de1fc0f8L,0xe766367360360370L,0xe00ef87fc38e3c77L}, // Q
        {0x7e07e07f077ff1ffL,0xc71e71ff7ff707e0L,0xe07e077077873871L}, // R
        {0xe407e07f0e7fe1f8L,0x00f007e01f803e00L,0x1f87fef0fe07e07eL}, // S
        {0x0060060060ffffffL,0x6006006006006006L,0x0600600600600600L}, // T
        {0x7c07c07e07e07c03L,0x07c07c07c07c07c0L,0x1f87fe70ee07c07cL}, // U
        {0xe706607e07e03e03L,0x9c19c38c38c30e70L,0x0f00f00f81d81d81L}, // V
        {0x7e07e07e07c03c03L,0xf66f6ef7ef7e67e0L,0x31c79e79e7be7fe7L}, // W
        {0x839c39c70ee07e07L,0xdc0f80f00f00f01fL,0xc03e0770e70e39c1L}, // X
        {0x839c70e70ee07e07L,0x600600f00f01f81fL,0x0600e00e00e00600L}, // Y
        {0x01c03807807ff7ffL,0x380380700f00e01eL,0xffffff00e00e01c0L}, // Z
        {0x80f03e0780f00400L,0x7801e00f00f03e07L,0x400f007803e00f00L}, // <
    };

    static int bandHeight(int width,int height) { return Math.min(height*3/4,width/3); }

    static Fields read(DocumentType type, int[] pixels, int width, int height) {
        int rows=bandHeight(width,height);
        if (width<400 || rows<80) return null;
        byte[] binary=new byte[rows*width];
        int[] queue=new int[binary.length];
        try {
            for (int contrast:new int[]{6,5,7}) {
                Fields value=read(type,pixels,width,height,rows,binary,queue,contrast);
                if (value!=null) return value;
                Arrays.fill(binary,(byte)0);
            }
            return null;
        } finally {
            Arrays.fill(binary,(byte)0);
            Arrays.fill(queue,0);
        }
    }

    private static Fields read(DocumentType type,int[] pixels,int width,int height,int rows,
                               byte[] binary,int[] queue,int contrast) {
        int start=(height-rows)/2;
        // Local contrast threshold from the paper behind the printed text.
        int tile=Math.max(24,width/26);
        for (int y=0;y<rows;y+=tile) for (int x=0;x<width;x+=tile) {
            int xmax=Math.min(x+tile,width), ymax=Math.min(y+tile,rows);
            int bright=0, dark=255;
            for (int j=y;j<ymax;j+=2) for (int i=x;i<xmax;i+=2) {
                int level=(pixels[(j+start)*width+i]>>8)&255;
                bright=Math.max(bright,level); dark=Math.min(dark,level);
            }
            if (bright-dark<40) continue;
            int threshold=(bright*contrast+dark*(10-contrast))/10;
            for (int j=y;j<ymax;j++) for(int i=x;i<xmax;i++)
                if (((pixels[(j+start)*width+i]>>8)&255)<threshold) binary[j*width+i]=1;
        }
        List<Glyph> glyphs=components(binary,width,rows,queue);
        if (glyphs.size()>220) return null;
        glyphs.sort(Comparator.comparingInt(Glyph::left));
        List<List<Glyph>> lines=new ArrayList<>();
        for (Glyph glyph:glyphs) {
            List<Glyph> best=null;
            int nearest=Integer.MAX_VALUE;
            for (List<Glyph> line:lines) {
                Glyph last=line.get(line.size()-1);
                int distance=Math.abs(glyph.center()-last.center());
                if (distance<nearest && distance<=Math.max(3,Math.max(glyph.height(),last.height())/3)
                        && last.right<glyph.left) { nearest=distance; best=line; }
            }
            if (best==null) { best=new ArrayList<>(); lines.add(best); }
            best.add(glyph);
        }
        int length=type==DocumentType.PASSPORT ? 44 : 30;
        List<String> candidates=new ArrayList<>();
        List<String> narrowZeros=new ArrayList<>();
        for (List<Glyph> line:lines) {
            if (line.size()!=length) continue;
            int span=line.get(length-1).left-line.get(0).left;
            if (span<width*.52) continue;
            double pitch=span/(double)(length-1);
            StringBuilder text=new StringBuilder(), alternate=new StringBuilder();
            for (int i=0;i<length;i++) {
                Glyph g=line.get(i);
                if (Math.abs(g.left-line.get(0).left-i*pitch)>pitch*.58) break;
                char c=identify(binary,width,g);
                text.append(c);
                // A zero in OCR-B is narrower than a capital O. At low resolution their
                // normalised outlines can coincide. Keep the primary reading intact.
                alternate.append(c=='O' && 3*(g.right-g.left+1)<=2*g.height() ? '0' : c);
            }
            if (text.length()==length) {
                candidates.add(text.toString());
                narrowZeros.add(alternate.toString());
            }
        }
        Fields value=parse(type,candidates);
        if (value==null && !narrowZeros.equals(candidates)) value=parse(type,narrowZeros);
        return value;
    }

    private static List<Glyph> components(byte[] data,int w,int h,int[] queue) {
        List<Glyph> glyphs=new ArrayList<>();
        for (int pos=0;pos<data.length;pos++) {
            if (data[pos]!=1) continue;
            int left=w,right=0,top=h,bottom=0;
            data[pos]=2;
            queue[0]=pos;
            int count=1;
            for(int q=0;q<count;q++) {
                int x=queue[q]%w,y=queue[q]/w;
                left=Math.min(left,x);right=Math.max(right,x);
                top=Math.min(top,y);bottom=Math.max(bottom,y);
                for (int j=Math.max(y-1,0);j<=Math.min(y+1,h-1);j++)
                    for(int i=Math.max(x-1,0);i<=Math.min(x+1,w-1);i++) {
                        int n=j*w+i;
                        if (data[n]==1) { data[n]=2;queue[count++]=n; }
                    }
            }
            if (bottom-top>=7 && right-left>=2 && bottom-top<w/12 && right-left<w/20 && count>=16)
                glyphs.add(new Glyph(left,top,right,bottom));
        }
        return glyphs;
    }

    private static char identify(byte[] binary,int stride,Glyph glyph) {
        long[] mask=new long[3];
        int w=glyph.right-glyph.left+1,h=glyph.height();
        for (int y=0;y<16;y++) for(int x=0;x<12;x++) {
            int index=12*y+x;
            int pos=(glyph.top+(2*y+1)*h/32)*stride+glyph.left+(2*x+1)*w/24;
            if(binary[pos]!=0) mask[index/64]|=1L<<(index%64);
        }
        int best=65;
        char result='?';
        for(int i=0;i<SHAPES.length;i++) {
            int score=0;
            for(int k=0;k<3;k++) score+=Long.bitCount(mask[k]^SHAPES[i][k]);
            if (score<best) { best=score; result=ALPHABET.charAt(i); }
        }
        return result;
    }

    private static boolean digit(String field,char value) {
        return value>='0' && value<='9' && MRZInfo.checkDigit(field)==value;
    }

    static Fields parse(DocumentType type,List<String> lines) {
        String first=null,second=null;
        for (String line:lines) {
            if (type==DocumentType.NATIONAL_ID && line.matches("I<SWE[A-Z0-9]{8}[A-Z0-9<][0-9]([0-9]{12}<<<|<{15})")) {
                if(first!=null) return null;
                first=line;
            } else if (type==DocumentType.NATIONAL_ID && line.matches("[0-9]{7}[MFX<][0-9]{7}SWE<{11}[0-9]")
                    || type==DocumentType.PASSPORT && line.matches("[A-Z0-9<]{9}[0-9]SWE[0-9]{7}[MFX<][0-9]{7}[A-Z0-9<]{15}[0-9]")) {
                if (second!=null) return null;
                second=line;
            }
        }
        if (second==null || type==DocumentType.NATIONAL_ID && first==null) return null;
        boolean card=type==DocumentType.NATIONAL_ID;
        String numbered=card ? first.substring(5,15) : second.substring(0,10);
        String born=card ? second.substring(0,7) : second.substring(13,20);
        String end=card ? second.substring(8,15) : second.substring(21,28);
        String composite=card ? first.substring(5)+born+end+second.substring(18,29)
            : numbered+born+second.substring(21,43);
        String number=numbered.substring(0,9), birth=born.substring(0,6), expiry=end.substring(0,6);
        if (!type.validNumber(number.replaceFirst("<+$","")) || !number.matches("[A-Z0-9]+<*")
            || !DocumentType.validDate(birth) || !DocumentType.validDate(expiry)
            || !digit(number,numbered.charAt(9)) || !digit(birth,born.charAt(6))
            || !digit(expiry,end.charAt(6)) || !digit(composite,second.charAt(second.length()-1))) return null;
        return new Fields(number.replaceFirst("<+$",""),birth,expiry);
    }
}
