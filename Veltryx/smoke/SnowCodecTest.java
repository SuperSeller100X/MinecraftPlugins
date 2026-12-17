package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.christmas.SnowBiomeCodec;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

/** Synthetic 26.3 biome-packet fixtures; no live server or client. */
public final class SnowCodecTest {
    private static int passed;
    public static void main(String[] args) {
        Random random = new Random(0x5A0B1E);
        int snow = 4, desert = 1, registry = 90, globalBits = 7;
        ByteArrayOutputStream source = new ByteArrayOutputStream();
        int[][] expected = new int[200][64];
        for (int section=0;section<expected.length;section++) {
            int kind=section%5, bits=kind==4?globalBits:kind;
            int[] values=new int[64];
            if (bits==0) {
                int id=section%2==0?desert:20; Arrays.fill(values,id); source.write(0); varint(source,id);
            } else {
                source.write(bits); int[] palette=null;
                if (bits<=3) {
                    palette=new int[1<<bits];
                    for(int i=0;i<palette.length;i++) palette[i]=i==0?desert:10+i;
                    varint(source,palette.length); for(int id:palette)varint(source,id);
                }
                int per=64/bits, wordCount=(64+per-1)/per; long[] words=new long[wordCount];
                for(int i=0;i<64;i++) {
                    int v=palette==null ? random.nextInt(registry) : random.nextInt(palette.length);
                    if(i%7==0) v=palette==null?desert:0;
                    values[i]=palette==null?v:palette[v]; words[i/per]|=(long)v<<((i%per)*bits);
                }
                for(long word:words) for(int shift=56;shift>=0;shift-=8) source.write((int)(word>>>shift)&255);
            }
            for(int i=0;i<64;i++) expected[section][i]=values[i]==desert?desert:snow;
        }
        byte[] input=source.toByteArray(), original=input.clone();
        byte[] mapped=SnowBiomeCodec.overlay(input,globalBits,registry,snow,desert);
        check("input packet is immutable",Arrays.equals(input,original));
        ByteBuffer in=ByteBuffer.wrap(mapped);
        for(int section=0;section<expected.length;section++) {
            int bits=Byte.toUnsignedInt(in.get());
            if(bits==0) {
                int id=varint(in);
                for(int i=0;i<64;i++) check("singleton section "+section, id==expected[section][i]);
            } else {
                check("mixed sections use one-bit palette",bits==1);
                check("mixed palette length",varint(in)==2);
                int zero=varint(in), one=varint(in); long word=in.getLong();
                for(int i=0;i<64;i++) check("desert retained section="+section+" cell="+i,
                        (((word>>>i)&1)==0?zero:one)==expected[section][i]);
            }
        }
        check("every output byte decoded",!in.hasRemaining());
        expectFailure("truncated packed data",new byte[]{1,2,4,1,0},globalBits,registry,snow,desert);
        expectFailure("wrong direct bit width",new byte[]{4,0},globalBits,registry,snow,desert);
        expectFailure("unknown biome",new byte[]{0,127},globalBits,registry,snow,desert);
        expectFailure("empty packet",new byte[]{},globalBits,registry,snow,desert);
        expectFailure("missing palette value",new byte[]{2,0},globalBits,registry,snow,desert);
        System.out.println("Snow biome packet codec doubles: "+passed+" passed.");
    }
    private static void varint(ByteArrayOutputStream out,int n){do{int b=n&127;n>>>=7;out.write(n==0?b:b|128);}while(n!=0);}
    private static int varint(ByteBuffer in){int result=0,shift=0;while(true){int b=Byte.toUnsignedInt(in.get());result|=(b&127)<<shift;if((b&128)==0)return result;shift+=7;}}
    private static void expectFailure(String message,byte[] bytes,int bits,int count,int snow,int desert) {
        boolean failed=false; try{SnowBiomeCodec.overlay(bytes,bits,count,snow,desert);}catch(IllegalArgumentException ex){failed=true;}
        check(message,failed);
    }
    private static void check(String message,boolean value){if(!value)throw new AssertionError(message);passed++;}
}
