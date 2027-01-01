package se.folkidentitet.tjipp;

import java.util.List;
import java.util.Base64;
import java.util.BitSet;
import java.util.zip.InflaterInputStream;
import org.jmrtd.lds.icao.MRZInfo;
import org.junit.Test;
import static org.junit.Assert.*;
import static se.folkidentitet.tjipp.DocumentType.*;

public class DocumentScanTest {
    private static final String TOP = "I<SWEXA00000023198208212384<<<";
    private static final String MIDDLE = "8208215F2701013SWE<<<<<<<<<<<2";

    @Test public void specimenCardAndMismatchedChecks() {
        assertEquals(new DocumentScan.Fields("XA0000002","820821","270101"),
            DocumentScan.parse(NATIONAL_ID,List.of(TOP,MIDDLE)));
        assertNull(DocumentScan.parse(NATIONAL_ID,List.of(TOP,MIDDLE,MIDDLE)));
        assertNull(DocumentScan.parse(PASSPORT,List.of(TOP,MIDDLE)));
        for (int index:new int[]{14,36,44,59}) {
            StringBuilder rows=new StringBuilder(TOP+MIDDLE);
            rows.setCharAt(index, '0');
            assertNull(DocumentScan.parse(NATIONAL_ID,List.of(rows.substring(0,30),rows.substring(30))));
        }
    }

    @Test public void swedishPassportRequiresCompositeCheck() {
        String number="XA00000023", born="8208215", expiry="300101";
        String tail=expiry+MRZInfo.checkDigit(expiry)+"<<<<<<<<<<<<<<0";
        String row=number+"SWE"+born+"F"+tail+MRZInfo.checkDigit(number+born+tail);
        assertEquals(new DocumentScan.Fields("XA0000002","820821",expiry),
            DocumentScan.parse(PASSPORT,List.of(row)));
        assertNull(DocumentScan.parse(PASSPORT,List.of(row.replace("820821","820822"))));
        assertNull(DocumentScan.parse(PASSPORT,List.of(row.replace("SWE","NOR"))));
        assertNull(DocumentScan.parse(PASSPORT,List.of(row.substring(0,42)+"1"+row.charAt(43))));
        assertNull(DocumentScan.parse(PASSPORT,List.of(row,row)));
    }

    @Test public void localReaderRecognisesBothDocumentFormats() throws Exception {
        // Synthetic OCR-B specimens at 32 pt, thresholded and packed one bit per pixel.
        for (DocumentType type:values()) {
            int width=type==PASSPORT ? 1126 : 768;
            int[] frame=new int[width*400];
            try (var source=getClass().getResourceAsStream("/"+type.name()+".txt");
                 var stream=new InflaterInputStream(Base64.getMimeDecoder().wrap(source))) {
                BitSet ink=BitSet.valueOf(stream.readAllBytes());
                for (int i=0;i<frame.length;i++) frame[i]=ink.get(i) ? 0xff000000 : 0xffffffff;
            }
            assertEquals(new DocumentScan.Fields("XA0000002","820821",type==PASSPORT ? "300101" : "270101"),
                DocumentScan.read(type,frame,width,400));
        }
    }

    @Test public void blankOrSmallFramesNeverProduceValues() {
        assertNull(DocumentScan.read(PASSPORT,new int[640*480],640,480));
        assertNull(DocumentScan.read(NATIONAL_ID,new int[64*48],64,48));
    }
}
