package dev.luma.tv;

import java.io.IOException;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Binary volume, filesystem, content-signature and extent fixtures. */
public final class DiscImageChecks {
    private static final int B = 2048;
    private static void check(boolean test,String label) { if (!test) throw new AssertionError(label); }
    private static void le(byte[] b,int at,long value,int n) {
        for (int i=0;i<n;i++) b[at+i] = (byte)(value >>> (8*i));
    }
    private static void both(byte[] b,int at,long value) {
        le(b,at,value,4);
        for (int i=0;i<4;i++) b[at+7-i]=(byte)(value >>> (8*i));
    }
    private static void text(byte[] b,int at,String s) {
        byte[] str = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(str,0,b,at,str.length);
    }
    private static void playlist(byte[] b,int p) {
        text(b,p,"MPLS0240"); b[p+11]=40; b[p+43]=42; b[p+47]=1;
        b[p+51]=34; text(b,p+52,"00042M2TS"); b[p+71]=90;
    }
    private static int record(byte[] b,int p,String name,int block,int size,int flags) {
        int n=name.length(),len=(33+n+1)&~1;
        b[p]=(byte)len; both(b,p+2,block); both(b,p+10,size); b[p+25]=(byte)flags;
        b[p+28]=1; b[p+31]=1; b[p+32]=(byte)n; text(b,p+33,name);
        return p+len;
    }
    private static byte[] iso(String mode) {
        byte[] b=new byte[48*B];
        int p=16*B; b[p]=1; text(b,p+1,"CD001"); b[p+6]=1; both(b,p+80,48);
        le(b,p+128,B,2); b[p+130]=8; record(b,p+156,"\0",20,B,2);
        b[17*B]=(byte)255; text(b,17*B+1,"CD001"); b[17*B+6]=1;
        if (mode.equals("dvd")) {
            record(b,20*B,"VIDEO_TS",21,B,2);
            p=record(b,21*B,"VIDEO_TS.IFO;1",22,64,0);
            p=record(b,p,"VTS_01_0.IFO;1",23,64,0);
            record(b,p,"VTS_01_1.VOB;1",24,B,0);
            text(b,22*B,"DVDVIDEO-VMG");text(b,23*B,"DVDVIDEO-VTS");le(b,24*B,0xba010000L,4);
            return b;
        }
        if (mode.equals("data")) {
            record(b,20*B,"HOLLYWOOD.MP4;1",22,B,0);
            text(b,22*B,"BDMV/PLAYLIST/00000.mpls INDX0200 MPLS0200");
            return b;
        }
        p=record(b,20*B,"BDMV",21,B,2);
        if (mode.equals("windows")) { p=record(b,p,"BOOTMGR;1",30,16,0); record(b,p,"SOURCES",31,B,2); }
        if (mode.equals("linux")) { p=record(b,p,"CASPER",30,B,2); record(b,p,"EFI",31,B,2); }
        p=record(b,21*B,"INDEX.BDMV;1",25,96,0);
        p=record(b,p,"PLAYLIST",22,B,2); record(b,p,"STREAM",23,B,2);
        record(b,22*B,"00001.MPLS;1",26,128,0);
        p=record(b,23*B,"00042.M2TS;1",27,B,128); record(b,p,"00042.M2TS;1",29,192,0);
        text(b,25*B,"INDX0240"); playlist(b,26*B); b[28*B-1]=17; b[29*B]=34;
        return b;
    }
    private static void tag(byte[] b,int at,int id,int location,int crcLen) {
        le(b,at,id,2);le(b,at+2,3,2);le(b,at+12,location,4);le(b,at+10,crcLen,2);
        int crc=0;
        for (int i=at+16;i<at+16+crcLen;i++) {
            crc^=(b[i]&255)<<8;
            for(int bit=0;bit<8;bit++) crc=((crc<<1)^((crc&32768)==0?0:0x1021))&65535;
        }
        le(b,at+8,crc,2);
        int sum=0;
        for(int i=0;i<16;i++) if(i!=4) sum+=b[at+i]&255;
        b[at+4]=(byte)sum;
    }
    private static int fid(byte[] b,int at,String name,boolean dir,int child,int sector,boolean wide) {
        byte[] nameBytes = name.getBytes(wide ? StandardCharsets.UTF_16BE : StandardCharsets.ISO_8859_1);
        int len=(38+1+nameBytes.length+3)&~3;
        le(b,at+16,1,2); b[at+18]=(byte)(dir?2:0); b[at+19]=(byte)(1+nameBytes.length);
        le(b,at+20,B,4);le(b,at+24,child,4);le(b,at+28,1,2);b[at+38]=(byte)(wide?16:8);
        System.arraycopy(nameBytes,0,b,at+39,nameBytes.length);tag(b,at,257,sector,len-16);
        return len;
    }
    private static int ad(byte[] b,int at,long length,int block,int part) {
        le(b,at,length,4);le(b,at+4,block,4);
        if(part>=0) {le(b,at+8,part,2);return 16;}
        return 8;
    }
    private static void fe(byte[] b,int at,int block,int type,int mode,int size,int ads,boolean extended) {
        int base=extended?216:176;
        le(b,at+20,4,2);b[at+27]=(byte)type;le(b,at+34,mode,2);le(b,at+56,size,8);
        le(b,at+base-4,ads,4);tag(b,at,extended?266:261,block,base+ads-16);
    }
    private static int meta(int logical) { return (284+(logical<4?10+logical:30+logical-4))*B; }
    private static byte[] udf(int revision,boolean mirror) {
        byte[] b=new byte[540*B];
        int p=256*B;le(b,p+16,3*B,4);le(b,p+20,257,4);tag(b,p,2,256,496);
        p=257*B;le(b,p+22,12,2);le(b,p+188,284,4);le(b,p+192,200,4);tag(b,p,5,257,496);
        p=258*B;le(b,p+212,B,4);le(b,p+240,revision,2);ad(b,p+248,B,0,1);
        le(b,p+264,70,4);le(b,p+268,2,4);int map=p+440;
        b[map]=1;b[map+1]=6;le(b,map+4,12,2);map+=6;b[map]=2;b[map+1]=64;
        text(b,map+5,"*UDF Metadata Partition");le(b,map+38,12,2);le(b,map+40,1,4);le(b,map+44,2,4);
        tag(b,p,6,258,494);tag(b,259*B,8,259,496);
        for(int copy=1;copy<=2;copy++) {
            p=(284+copy)*B;ad(b,p+176,4*B,10,-1);ad(b,p+184,12*B,30,-1);
            fe(b,p,copy,249+copy,0,16*B,16,false);
        }
        if(mirror) b[285*B+4]^=1;
        p=meta(0);ad(b,p+400,B,1,1);tag(b,p,256,0,496);
        p=meta(1);int n=fid(b,p+216,"BDMV",true,2,1,false);fe(b,p,1,4,3,n,n,true);
        p=meta(2);n=fid(b,p+176,"index.bdmv",false,5,2,false);
        n+=fid(b,p+176+n,"PLAYLIST",true,3,2,true);n+=fid(b,p+176+n,"STREAM",true,4,2,false);
        fe(b,p,2,4,3,n,n,false);
        n=fid(b,meta(10),"00001.mpls",false,6,10,false);
        p=meta(3);ad(b,p+216,n,10,-1);fe(b,p,3,4,0,n,8,true);
        p=meta(4);n=fid(b,p+216,"00042.m2ts",false,7,4,true);fe(b,p,4,4,3,n,n,true);
        p=meta(5);ad(b,p+216,96,90,0);fe(b,p,5,5,1,96,16,true);text(b,(284+90)*B,"INDX0200");
        p=meta(6);playlist(b,p+176);fe(b,p,6,5,3,128,128,false);
        p=meta(7);ad(b,p+216,B,91,0);ad(b,p+232,0xc0000000L|B,93,0);fe(b,p,7,5,1,B+192,32,true);
        p=(284+93)*B;le(b,p+20,16,4);ad(b,p+24,192,92,0);tag(b,p,258,93,24);
        b[(284+92)*B-1]=17;b[(284+92)*B]=34;
        return b;
    }
    private static DiscImage inspect(byte[] b) throws IOException {
        return DiscImage.inspect(new DiscImage.Reader() {
            public long size() { return b.length; }
            public byte[] read(long at,int len) {
                check(at>=0 && len>=0 && at<=b.length-len && len<=DiscImage.MAX_READ,"range bounds");
                return Arrays.copyOfRange(b,(int)at,(int)at+len);
            }
        });
    }
    private static void bluray(DiscImage image) throws Exception {
        check(image.kind==DiscImage.Kind.BLURAY,"Blu-ray evidence");
        check(image.list("/bdmv/playlist").size()==1,"playlist listing");
        DiscImage.File clip=image.file("/BDMV/stream/00042.m2ts");
        check(clip!=null && clip.size==B+192 && clip.extents.size()==2,"all clip extents");
        check(Arrays.equals(image.read(clip,B-1,2),new byte[]{17,34}),"read across allocation boundary");
        check(image.file("/BDMV/../stream")==null && image.file("/bdmv")==null,"file-only lookup");
        try { image.read(clip,clip.size,1); throw new AssertionError("out-of-file read"); }
        catch(DiscImage.Invalid expected) { }
    }
    private static int compareFiles(DiscImage image,java.io.File reference,String path) throws IOException {
        java.io.File source = new java.io.File(reference,path);
        if (source.isDirectory()) {
            java.io.File[] children = source.listFiles();
            if (children == null) throw new IOException("Could not read fixture directory");
            int count = 0;
            for (java.io.File child : children) count += compareFiles(image,reference,path + "/" + child.getName());
            return count;
        }
        DiscImage.File file = image.file(path);
        check(file != null && file.size == source.length(),"source file size for " + path);
        try (FileInputStream input = new FileInputStream(source)) {
            byte[] expected = new byte[65536];
            long pos = 0;
            for (int n; (n=input.read(expected)) >= 0;) {
                byte[] actual = image.read(file,pos,n);
                for (int i=0;i<n;i++) check(actual[i] == expected[i],"source file byte mismatch");
                pos += n;
            }
        }
        return 1;
    }
    public static void main(String[] args) throws Exception {
        bluray(inspect(iso("bd")));
        bluray(inspect(udf(0x250,false))); bluray(inspect(udf(0x260,true)));
        check(inspect(iso("windows")).kind==DiscImage.Kind.INSTALLER,"Windows installer with copied BDMV");
        check(inspect(iso("linux")).kind==DiscImage.Kind.INSTALLER,"Linux installer with copied BDMV");
        check(inspect(iso("data")).kind==DiscImage.Kind.DATA,"data disc with marker strings");
        byte[] copy=iso("bd");copy[25*B]='X';check(inspect(copy).kind==DiscImage.Kind.DATA,"fake BDMV signatures");
        copy=iso("bd");copy[26*B+11]=0;check(inspect(copy).kind==DiscImage.Kind.DATA,"header without a playlist");
        copy=iso("bd");text(copy,26*B+52,"00043");check(inspect(copy).kind==DiscImage.Kind.DATA,"unreferenced video clip");
        check(inspect(iso("dvd")).kind==DiscImage.Kind.DVD,"DVD Video VMG/VTS and VOB pack");
        check(inspect(new byte[8192]).kind==DiscImage.Kind.UNKNOWN,"random ISO extension cannot identify a film");
        byte[] corrupt=udf(0x260,false);corrupt[258*B+100]^=1;
        check(inspect(corrupt).kind==DiscImage.Kind.UNKNOWN,"corrupt volume descriptor CRC");
        check(inspect(Arrays.copyOf(iso("bd"),22*B)).kind==DiscImage.Kind.UNKNOWN,"incomplete ISO volume");
        System.out.println("PASS ISO 9660/DVD, UDF 2.50/2.60 metadata, mirror, fragmented clips and installer exclusion");
        for(String path:args) try(RandomAccessFile f=new RandomAccessFile(path,"r")) {
            long size=f.length();
            DiscImage image=DiscImage.inspect(new DiscImage.Reader() {
                public long size(){return size;}
                public byte[] read(long at,int n)throws IOException {f.seek(at);byte[] bytes=new byte[n];f.readFully(bytes);return bytes;}
            });
            check(image.kind==DiscImage.Kind.BLURAY,"authored disc filesystem");
            String source = System.getProperty("disc.reference");
            if (source != null) {
                int files = compareFiles(image,new java.io.File(source),"BDMV");
                System.out.println("PASS " + files + " original files compared byte for byte");
            }
            System.out.println("PASS authored BDMV image");
        }
    }
}
