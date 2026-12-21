package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.EditInput;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;

import java.util.Arrays;

/** CPU copies only, never retains a live mesh, worker scratch, a level or an upload.
 * One job owns both banks until it completes. Input comparisons are exact, including
 * every cell in the 3x3 rows touched by face selection and diagonal AO. */
public final class EditRows {
    private static final int MAX_WORDS=65536;
    private static final int SIDE=18;
    private static final class Bank {
        final int[] samples = new int[Cell.COUNT];
        final byte[] valid = new byte[SIDE*SIDE];
        final int[] start = new int[256], mask = new int[256], length = new int[256*Layer.COUNT];
        int[] words = new int[1024];
        int used;

        void reset() {
            Arrays.fill(valid,(byte)0);
            Arrays.fill(mask,0);
            used=0;
        }

        boolean sample(EditInput data,int row) {
            if (valid[row]!=0) return valid[row]>0;
            int first=row*SIDE;
            for (int i=first; i<first+SIDE; i++) {
                int value=data.editSample(i);
                if (value<0) {
                    valid[row]=-1;
                    return false;
                }
                samples[i]=value;
            }
            valid[row]=1;
            return true;
        }
    }
    private Bank old=new Bank(), next=new Bank();
    private EditInput.Generation generation;
    private boolean ambient;
    private int reused;

    void begin(EditInput input) {
        EditInput.Generation token=input.editGeneration();
        if (generation!=token || ambient!=input.editAmbient()) old.reset();
        generation=token;
        ambient=input.editAmbient();
        next.reset();
        reused=0;
    }

    private boolean stable(EditInput data,int y,int z,boolean compare) {
        int first=y*SIDE+z;
        for (int j=first;j<=first+2*SIDE;j+=SIDE) {
            for (int i=j;i<j+3;i++) if (!next.sample(data,i)) return false;
            if (compare && !Arrays.equals(old.samples,j*SIDE,(j+3)*SIDE,
                    next.samples,j*SIDE,(j+3)*SIDE)) return false;
        }
        return true;
    }

    int match(EditInput data,int y,int z) {
        int mask=old.mask[z*16+y];
        if (mask==0 || !stable(data,y,z,true)) return 0;
        reused++;
        return mask;
    }

    int length(int row,int layer) { return old.length[row*Layer.COUNT+layer]; }

    void copy(int row,int offset,int[] dst,int at,int n) {
        System.arraycopy(old.words,old.start[row]+offset,dst,at,n);
    }

    void retain(EditInput data,int y,int z,int[][] words,int[] before,int[] used,boolean matched) {
        int length=0;
        for (int i=0;i<Layer.COUNT;i++) length+=used[i]-before[i];
        if (length==0 || length>MAX_WORDS-next.used || !matched && !stable(data,y,z,false)) return;
        if (next.used+length>next.words.length)
            next.words=Arrays.copyOf(next.words,Math.min(MAX_WORDS,Math.max(next.used+length,next.words.length*2)));
        int row=z*16+y;
        next.start[row]=next.used;
        for (int i=0;i<Layer.COUNT;i++) {
            int size=used[i]-before[i];
            if (size==0) continue;
            next.mask[row]|=1<<i;
            next.length[row*Layer.COUNT+i]=size;
            System.arraycopy(words[i],before[i],next.words,next.used,size);
            next.used+=size;
        }
    }

    void complete() {
        var tmp=old;
        old=next;
        next=tmp;
    }
    public int reused() { return reused; }

    /** At most eight retained sections per world. A key only finds candidates.
     * Old data is never applied without checking its token and exact samples. */
    public static final class Cache {
        private final Long2ObjectLinkedOpenHashMap<EditRows> entries=new Long2ObjectLinkedOpenHashMap<>();
        public synchronized EditRows take(long key) {
            var rows=entries.remove(key);
            if (rows!=null) return rows;
            if (entries.size()<8) return new EditRows();
            rows=entries.removeFirst();
            rows.generation=null;
            return rows;
        }
        public synchronized void put(long key,EditRows rows) {
            if (entries.size()>=8) entries.removeFirst();
            entries.putAndMoveToLast(key,rows);
        }
    }
}
