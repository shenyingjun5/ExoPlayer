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
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Regression for error and cursor parity when stts ends after reading two sample sizes. */
@RunWith(AndroidJUnit4.class)
public final class Mp4TruncatedSttsCursorTest {
  @Test public void truncatedStts_keepsOriginalExceptionAndAllBoxPositions() throws Exception {
    Track track = new Track(1, C.TRACK_TYPE_VIDEO, 1000, 1000, C.TIME_UNSET,
        new Format.Builder().setSampleMimeType("video/avc").build(),
        Track.TRANSFORMATION_NONE, null, 4, null, null);
    Atom.ContainerAtom original = table();
    Atom.ContainerAtom candidate = table();
    Throwable expected = failure(track, original, false);
    Throwable actual = failure(track, candidate, true);
    assertThat(expected).isInstanceOf(ArrayIndexOutOfBoundsException.class);
    assertThat(actual.getClass()).isEqualTo(expected.getClass());
    // Original .37 has already consumed two variable sample sizes before stts fails.
    assertThat(original.getLeafAtomOfType(Atom.TYPE_stsz).data.getPosition()).isEqualTo(28);
    int[] types = {Atom.TYPE_stsz, Atom.TYPE_stco, Atom.TYPE_stsc, Atom.TYPE_stts,
        Atom.TYPE_ctts, Atom.TYPE_stss};
    for (int type : types) {
      assertThat(candidate.getLeafAtomOfType(type).data.getPosition())
          .isEqualTo(original.getLeafAtomOfType(type).data.getPosition());
    }
  }

  private static Throwable failure(Track track, Atom.ContainerAtom table, boolean enabled)
      throws Exception {
    Method method = AtomParsers.class.getDeclaredMethod("parseStbl", Track.class,
        Atom.ContainerAtom.class, GaplessInfoHolder.class, boolean.class);
    method.setAccessible(true);
    try {
      method.invoke(null, track, table, new GaplessInfoHolder(), enabled);
    } catch (InvocationTargetException e) {
      return e.getCause();
    }
    throw new AssertionError("The deliberately truncated stts must fail");
  }

  private static Atom.ContainerAtom table() {
    Atom.ContainerAtom table = new Atom.ContainerAtom(Atom.TYPE_stbl, 0);
    table.add(atom(Atom.TYPE_stsz, 0, 4, 4, 5, 6, 7));
    table.add(atom(Atom.TYPE_stco, 3, 100, 200, 300));
    table.add(atom(Atom.TYPE_stsc, 2, 1, 2, 1, 2, 1, 1));
    // Two stts runs are declared; the second delta is missing.
    table.add(atom(Atom.TYPE_stts, 2, 2, 100, 2));
    table.add(atom(Atom.TYPE_ctts, 3, 2, -100, 1, 200, 1, 0));
    table.add(atom(Atom.TYPE_stss, 2, 1, 3));
    return table;
  }

  private static Atom.LeafAtom atom(int type, int... values) {
    ByteBuffer bytes = ByteBuffer.allocate(12 + values.length * 4);
    bytes.putInt(bytes.capacity()).putInt(type).putInt(0);
    for (int value : values) bytes.putInt(value);
    return new Atom.LeafAtom(type, new ParsableByteArray(bytes.array()));
  }
}
