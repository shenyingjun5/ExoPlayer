/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.android.exoplayer2.extractor.mp4;

import static com.google.common.truth.Truth.assertThat;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.extractor.GaplessInfoHolder;
import com.google.android.exoplayer2.util.ParsableByteArray;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Differential tests for bounded MP4 chunk and composition-table decoding. */
@RunWith(AndroidJUnit4.class)
public final class Mp4BatchedTablesTest {
  @Test public void variableChunkRuns_preserveUnsignedOffsets() throws Exception {
    Atom.ContainerAtom table = sampleTable();
    int[] sizes = {4, 5, 6, 7};
    long[] offsets = new long[4];
    assertThat(chunks(table, sizes, offsets)).isTrue();
    assertThat(offsets).isEqualTo(new long[] {4294967280L, 4294967284L, 2147483649L,
        4294967295L});
    assertThat(table.getLeafAtomOfType(Atom.TYPE_stco).data.getPosition()).isEqualTo(0);
    assertThat(table.getLeafAtomOfType(Atom.TYPE_stsc).data.getPosition()).isEqualTo(0);
  }

  @Test public void compositionRuns_preserveSignedOffsets() throws Exception {
    Atom.ContainerAtom table = sampleTable();
    long[] composition = new long[4];
    assertThat(composition(table, composition)).isTrue();
    assertThat(composition).isEqualTo(new long[] {-100, -100, 200, 0});
    assertThat(table.getLeafAtomOfType(Atom.TYPE_ctts).data.getPosition()).isEqualTo(0);
  }

  @Test public void malformedMappings_doNotConsumeInput() throws Exception {
    Atom.ContainerAtom truncated = sampleTable();
    replace(truncated, Atom.TYPE_stco, atom(Atom.TYPE_stco, 3, 1, 2));
    assertThat(chunks(truncated, new int[] {4, 5, 6, 7}, new long[4])).isFalse();
    assertThat(truncated.getLeafAtomOfType(Atom.TYPE_stco).data.getPosition()).isEqualTo(0);
    Atom.ContainerAtom overfull = sampleTable();
    replace(overfull, Atom.TYPE_stsc, atom(Atom.TYPE_stsc, 1, 1, 2, 1));
    assertThat(chunks(overfull, new int[] {4, 5, 6, 7}, new long[4])).isFalse();
    Atom.ContainerAtom invalidCtts = sampleTable();
    replace(invalidCtts, Atom.TYPE_ctts, atom(Atom.TYPE_ctts, 2, 0, 99, 4, 1));
    assertThat(composition(invalidCtts, new long[4])).isFalse();
    assertThat(invalidCtts.getLeafAtomOfType(Atom.TYPE_ctts).data.getPosition()).isEqualTo(0);
  }

  @Test public void batchesCrossBoundaries_withoutChangingOutput() throws Exception {
    int count = 600;
    int[] stco = new int[count + 1];
    int[] stsc = new int[1 + 3 * count];
    int[] ctts = new int[1 + 2 * count];
    int[] sizes = new int[count];
    stco[0] = count; stsc[0] = count; ctts[0] = count;
    for (int i = 0; i < count; i++) {
      stco[i + 1] = 0x80000000 + i * 100;
      stsc[1 + 3 * i] = i + 1;
      stsc[2 + 3 * i] = 1;
      stsc[3 + 3 * i] = 1;
      ctts[1 + 2 * i] = 1;
      ctts[2 + 2 * i] = i - 300;
      sizes[i] = 9;
    }
    Atom.ContainerAtom table = new Atom.ContainerAtom(Atom.TYPE_stbl, 0);
    table.add(atom(Atom.TYPE_stco, stco));
    table.add(atom(Atom.TYPE_stsc, stsc));
    table.add(atom(Atom.TYPE_ctts, ctts));
    long[] offsets = new long[count];
    long[] composition = new long[count];
    assertThat(chunks(table, sizes, offsets)).isTrue();
    assertThat(composition(table, composition)).isTrue();
    for (int i = 0; i < count; i++) {
      assertThat(offsets[i]).isEqualTo(2147483648L + i * 100L);
      assertThat(composition[i]).isEqualTo(i - 300);
    }
  }

  @Test public void fullSampleTable_matchesOldPathAndCursors() throws Exception {
    Track track = new Track(1, C.TRACK_TYPE_VIDEO, 1000, 1000, C.TIME_UNSET,
        new Format.Builder().setSampleMimeType("video/avc").build(),
        Track.TRANSFORMATION_NONE, null, 4, null, null);
    Atom.ContainerAtom oldAtoms = sampleTable();
    Atom.ContainerAtom fastAtoms = sampleTable();
    TrackSampleTable oldTable = parse(track, oldAtoms, false);
    TrackSampleTable fastTable = parse(track, fastAtoms, true);
    assertThat(fastTable.offsets).isEqualTo(oldTable.offsets);
    assertThat(fastTable.sizes).isEqualTo(oldTable.sizes);
    assertThat(fastTable.timestampsUs).isEqualTo(oldTable.timestampsUs);
    assertThat(fastTable.flags).isEqualTo(oldTable.flags);
    assertThat(fastTable.maximumSize).isEqualTo(oldTable.maximumSize);
    assertThat(fastTable.durationUs).isEqualTo(oldTable.durationUs);
    int[] types = {Atom.TYPE_stco, Atom.TYPE_stsc, Atom.TYPE_stsz, Atom.TYPE_stts,
        Atom.TYPE_ctts, Atom.TYPE_stss};
    for (int type : types) {
      assertThat(fastAtoms.getLeafAtomOfType(type).data.getPosition())
          .isEqualTo(oldAtoms.getLeafAtomOfType(type).data.getPosition());
    }
    assertThat(chunks(sampleTable(), new int[] {4, 5, 6, 7}, new long[4])).isTrue();
    assertThat(composition(sampleTable(), new long[4])).isTrue();
  }

  private static boolean chunks(Atom.ContainerAtom table, int[] sizes, long[] offsets)
      throws Exception {
    Method m = AtomParsers.class.getDeclaredMethod("fillChunkOffsets", Atom.ContainerAtom.class,
        int[].class, long[].class);
    m.setAccessible(true);
    return (Boolean) m.invoke(null, table, sizes, offsets);
  }

  private static boolean composition(Atom.ContainerAtom table, long[] output) throws Exception {
    Method m = AtomParsers.class.getDeclaredMethod("fillCompositionOffsets",
        Atom.ContainerAtom.class, long[].class);
    m.setAccessible(true);
    return (Boolean) m.invoke(null, table, output);
  }

  private static TrackSampleTable parse(Track track, Atom.ContainerAtom table, boolean fast)
      throws Exception {
    Method m = AtomParsers.class.getDeclaredMethod("parseStbl", Track.class,
        Atom.ContainerAtom.class, GaplessInfoHolder.class, boolean.class);
    m.setAccessible(true);
    return (TrackSampleTable) m.invoke(null, track, table, new GaplessInfoHolder(), fast);
  }

  private static Atom.ContainerAtom sampleTable() {
    Atom.ContainerAtom table = new Atom.ContainerAtom(Atom.TYPE_stbl, 0);
    table.add(atom(Atom.TYPE_stsz, 0, 4, 4, 5, 6, 7));
    table.add(atom(Atom.TYPE_stco, 3, 0xfffffff0, 0x80000001, 0xffffffff));
    table.add(atom(Atom.TYPE_stsc, 2, 1, 2, 1, 2, 1, 1));
    table.add(atom(Atom.TYPE_stts, 1, 4, 100));
    table.add(atom(Atom.TYPE_ctts, 3, 2, -100, 1, 200, 1, 0));
    table.add(atom(Atom.TYPE_stss, 2, 1, 3));
    return table;
  }

  private static void replace(Atom.ContainerAtom table, int type, Atom.LeafAtom replacement) {
    table.leafChildren.remove(table.getLeafAtomOfType(type));
    table.add(replacement);
  }

  private static Atom.LeafAtom atom(int type, int... values) {
    ByteBuffer bytes = ByteBuffer.allocate(12 + values.length * 4);
    bytes.putInt(bytes.capacity()).putInt(type).putInt(0);
    for (int value : values) bytes.putInt(value);
    return new Atom.LeafAtom(type, new ParsableByteArray(bytes.array()));
  }
}
