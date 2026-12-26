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
import com.google.android.exoplayer2.util.Util;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Random;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Compares the optimized sample-table path with the original parser on identical atoms. */
@RunWith(AndroidJUnit4.class)
public final class Mp4SampleTableFastPathTest {
  @Test
  public void variableSizesAndReorderedCompositionTimes_matchOriginal() throws Exception {
    assertEquivalent(track(null, null), true);
  }

  @Test
  public void editListWithReorderedCompositionTimes_matchOriginal() throws Exception {
    Track edited = track(new long[] { 350 }, new long[] { 0 });
    assertEquivalent(edited, true);
    assertThat(parse(edited, table(false), true).sampleCount).isGreaterThan(0);
  }

  @Test
  public void compactSizes_fallBackToOriginal() throws Exception {
    Atom.ContainerAtom atom = table(true);
    assertThat(eligible(track(null, null), atom)).isFalse();
    assertTablesEqual(parse(track(null, null), table(true), false),
        parse(track(null, null), table(true), true));
  }

  @Test
  public void aacWithChangingChunksAnd64BitOffsets_matchesOriginal() throws Exception {
    Track audio = new Track(2, C.TRACK_TYPE_AUDIO, 48000, 1000, C.TIME_UNSET,
        new Format.Builder().setSampleMimeType("audio/mp4a-latm").setSampleRate(48000).build(),
        Track.TRANSFORMATION_NONE, null, 0, null, null);
    Atom.ContainerAtom original = varyingChunks();
    Atom.ContainerAtom fast = varyingChunks();
    assertThat(eligible(audio, fast)).isTrue();
    assertTablesEqual(parse(audio, original, false), parse(audio, fast, true));
  }

  @Test
  public void seekIndices_matchOriginalAtRandomTimes() throws Exception {
    TrackSampleTable original = parse(track(null, null), table(false), false);
    TrackSampleTable fast = parse(track(null, null), table(false), true);
    Random random = new Random(58412);
    for (int i = 0; i < 1000; i++) {
      long timeUs = random.nextInt(800000) - 200000;
      assertThat(fast.getIndexOfEarlierOrEqualSynchronizationSample(timeUs))
          .isEqualTo(original.getIndexOfEarlierOrEqualSynchronizationSample(timeUs));
      assertThat(fast.getIndexOfLaterOrEqualSynchronizationSample(timeUs))
          .isEqualTo(original.getIndexOfLaterOrEqualSynchronizationSample(timeUs));
    }
  }

  private static Atom.ContainerAtom varyingChunks() {
    Atom.ContainerAtom result = table(false);
    result.leafChildren.remove(result.getLeafAtomOfType(Atom.TYPE_stco));
    result.add(atom(Atom.TYPE_co64, 3, 0, 100, 1, 200, 1, 300));
    replace(result, Atom.TYPE_stsc, atom(Atom.TYPE_stsc, 2, 1, 2, 1, 2, 1, 1));
    return result;
  }

  @Test
  public void missingSyncTableAndIncompleteChunks_matchOriginalAndConsumedPosition()
      throws Exception {
    Atom.ContainerAtom original = table(false);
    Atom.ContainerAtom fast = table(false);
    original.leafChildren.remove(original.getLeafAtomOfType(Atom.TYPE_stss));
    fast.leafChildren.remove(fast.getLeafAtomOfType(Atom.TYPE_stss));
    replace(original, Atom.TYPE_stco, atom(Atom.TYPE_stco, 1, 100));
    replace(fast, Atom.TYPE_stco, atom(Atom.TYPE_stco, 1, 100));
    Track track = track(null, null);
    assertTablesEqual(parse(track, original, false), parse(track, fast, true));
    assertThat(fast.getLeafAtomOfType(Atom.TYPE_stsz).data.getPosition())
        .isEqualTo(original.getLeafAtomOfType(Atom.TYPE_stsz).data.getPosition());
  }

  @Test
  public void fixedTruncatedAndSignedSizes_doNotEnterFastPath() throws Exception {
    Track track = track(null, null);
    Atom.ContainerAtom fixed = table(false);
    replace(fixed, Atom.TYPE_stsz, atom(Atom.TYPE_stsz, 9, 4));
    assertThat(eligible(track, fixed)).isFalse();
    Atom.ContainerAtom truncated = table(false);
    replace(truncated, Atom.TYPE_stsz, atom(Atom.TYPE_stsz, 0, 4, 4, 5));
    assertThat(eligible(track, truncated)).isFalse();
    Atom.ContainerAtom signed = table(false);
    replace(signed, Atom.TYPE_stsz, atom(Atom.TYPE_stsz, 0, 4, 4, 5, 6, -1));
    assertThat(eligible(track, signed)).isFalse();
    Atom.ContainerAtom fixedOriginal = table(false);
    replace(fixedOriginal, Atom.TYPE_stsz, atom(Atom.TYPE_stsz, 9, 4));
    assertTablesEqual(parse(track, fixedOriginal, false), parse(track, fixed, true));
    // A missing chunk means the trailing invalid or absent sizes are never consumed by the
    // original parser. The optimized entry point must therefore fall back without reading them.
    Atom.ContainerAtom shortOriginal = table(false);
    Atom.ContainerAtom shortFast = table(false);
    replace(shortOriginal, Atom.TYPE_stsz, atom(Atom.TYPE_stsz, 0, 4, 4, 5));
    replace(shortFast, Atom.TYPE_stsz, atom(Atom.TYPE_stsz, 0, 4, 4, 5));
    replace(shortOriginal, Atom.TYPE_stco, atom(Atom.TYPE_stco, 1, 100));
    replace(shortFast, Atom.TYPE_stco, atom(Atom.TYPE_stco, 1, 100));
    assertTablesEqual(parse(track, shortOriginal, false), parse(track, shortFast, true));
    Atom.ContainerAtom signedOriginal = table(false);
    Atom.ContainerAtom signedFast = table(false);
    replace(signedOriginal, Atom.TYPE_stsz, atom(Atom.TYPE_stsz, 0, 4, 4, 5, 6, -1));
    replace(signedFast, Atom.TYPE_stsz, atom(Atom.TYPE_stsz, 0, 4, 4, 5, 6, -1));
    replace(signedOriginal, Atom.TYPE_stco, atom(Atom.TYPE_stco, 1, 100));
    replace(signedFast, Atom.TYPE_stco, atom(Atom.TYPE_stco, 1, 100));
    assertTablesEqual(parse(track, signedOriginal, false), parse(track, signedFast, true));
  }

  @Test
  public void editedTimestampScaling_matchesOriginalForExtremeValues() throws Exception {
    Method method = AtomParsers.class.getDeclaredMethod("scaleEditedTimestamps", long[].class,
        int.class, int.class, long.class, long.class, long.class, boolean.class, long[].class,
        int.class);
    method.setAccessible(true);
    Random random = new Random(78123);
    long[] scales = {1000, 48000, 90000, 1000000, 2000000, 3, 1000003};
    for (long scale : scales) {
      for (int round = 0; round < 100; round++) {
        long[] input = {Long.MIN_VALUE, Long.MAX_VALUE, 0, random.nextLong(), random.nextLong()};
        long edit = random.nextLong();
        long pts = random.nextLong();
        boolean trim = (round & 1) == 0;
        long[] actual = new long[input.length];
        method.invoke(null, input, 0, input.length, edit, scale, pts, trim, actual, 0);
        for (int i = 0; i < input.length; i++) {
          long value = Util.scaleLargeTimestamp(input[i] - edit, C.MICROS_PER_SECOND, scale);
          assertThat(actual[i]).isEqualTo(pts + (trim ? Math.max(0, value) : value));
        }
      }
    }
  }

  @Test
  public void twoTrackMerge_matchesGenericSelectionWithTiesAndReorderedTimes() throws Exception {
    Method method = Mp4Extractor.class.getDeclaredMethod("calculateTwoTrackAccumulatedSampleSizes",
        TrackSampleTable.class, TrackSampleTable.class);
    method.setAccessible(true);
    Random random = new Random(54821);
    for (int round = 0; round < 500; round++) {
      int firstCount = 1 + random.nextInt(20);
      int secondCount = 1 + random.nextInt(20);
      TrackSampleTable first = randomTable(firstCount, random);
      TrackSampleTable second = randomTable(secondCount, random);
      long[][] actual = (long[][]) method.invoke(null, first, second);
      long[][] expected = referenceMerge(first, second);
      assertThat(actual[0]).isEqualTo(expected[0]);
      assertThat(actual[1]).isEqualTo(expected[1]);
    }
  }

  @Test
  public void twoTrackMerge_emptyTracks_matchGenericSelection() throws Exception {
    TrackSampleTable empty = mergeTable(new long[0], new int[0]);
    TrackSampleTable nonempty = mergeTable(new long[] {2, 1}, new int[] {7, 11});
    assertMergeMatches(empty, empty);
    assertMergeMatches(empty, nonempty);
    assertMergeMatches(nonempty, empty);
  }

  @Test
  public void twoTrackMerge_equalSingleSamples_selectsSecondTrackFirst() throws Exception {
    TrackSampleTable first = mergeTable(new long[] {4}, new int[] {3});
    TrackSampleTable second = mergeTable(new long[] {4}, new int[] {5});
    long[][] result = assertMergeMatches(first, second);
    assertThat(result[0]).isEqualTo(new long[] {5});
    assertThat(result[1]).isEqualTo(new long[] {0});
  }

  @Test
  public void twoTrackMerge_nonMonotonicExtremeTimesAndSizes_matchGenericSelection()
      throws Exception {
    TrackSampleTable first = mergeTable(
        new long[] {Long.MAX_VALUE, Long.MIN_VALUE, 0, Long.MAX_VALUE},
        new int[] {Integer.MAX_VALUE, -1, 0, Integer.MIN_VALUE});
    TrackSampleTable second = mergeTable(
        new long[] {Long.MAX_VALUE, 0, Long.MIN_VALUE, Long.MAX_VALUE},
        new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE, 13, -2});
    assertMergeMatches(first, second);
  }

  @Test
  public void twoTrackMerge_bothPossibleTails_matchGenericSelection() throws Exception {
    TrackSampleTable early = mergeTable(new long[] {0, 1, 2}, new int[] {1, 2, 3});
    TrackSampleTable late = mergeTable(new long[] {10, 11}, new int[] {4, 5});
    assertMergeMatches(early, late);
    assertMergeMatches(late, early);
  }

  private static TrackSampleTable mergeTable(long[] times, int[] sizes) {
    return new TrackSampleTable(track(null, null), new long[times.length], sizes, 0, times,
        new int[times.length], 0);
  }

  private static long[][] assertMergeMatches(TrackSampleTable first, TrackSampleTable second)
      throws Exception {
    Method method = Mp4Extractor.class.getDeclaredMethod("calculateTwoTrackAccumulatedSampleSizes",
        TrackSampleTable.class, TrackSampleTable.class);
    method.setAccessible(true);
    long[][] actual = (long[][]) method.invoke(null, first, second);
    long[][] expected = referenceMerge(first, second);
    assertThat(actual[0]).isEqualTo(expected[0]);
    assertThat(actual[1]).isEqualTo(expected[1]);
    return actual;
  }

  private static TrackSampleTable randomTable(int count, Random random) {
    int[] sizes = new int[count];
    long[] timestamps = new long[count];
    for (int i = 0; i < count; i++) {
      sizes[i] = random.nextInt(10000);
      timestamps[i] = random.nextInt(7) - 3;
    }
    timestamps[0] = Long.MAX_VALUE;
    return new TrackSampleTable(track(null, null), new long[count], sizes, 9999, timestamps,
        new int[count], 0);
  }

  private static long[][] referenceMerge(TrackSampleTable first, TrackSampleTable second) {
    TrackSampleTable[] tables = {first, second};
    long[][] result = {new long[first.sampleCount], new long[second.sampleCount]};
    int[] indices = new int[2];
    long total = 0;
    while (indices[0] < first.sampleCount || indices[1] < second.sampleCount) {
      long minimum = Long.MAX_VALUE;
      int selected = -1;
      for (int i = 0; i < 2; i++) {
        if (indices[i] < tables[i].sampleCount && tables[i].timestampsUs[indices[i]] <= minimum) {
          minimum = tables[i].timestampsUs[indices[i]];
          selected = i;
        }
      }
      int index = indices[selected]++;
      result[selected][index] = total;
      total += tables[selected].sizes[index];
    }
    return result;
  }

  private static void replace(Atom.ContainerAtom table, int type, Atom.LeafAtom replacement) {
    table.leafChildren.remove(table.getLeafAtomOfType(type));
    table.add(replacement);
  }

  private static void assertEquivalent(Track track, boolean expectedFast) throws Exception {
    assertThat(eligible(track, table(false))).isEqualTo(expectedFast);
    assertTablesEqual(parse(track, table(false), false), parse(track, table(false), true));
  }

  private static boolean eligible(Track track, Atom.ContainerAtom atom) throws Exception {
    Method method = AtomParsers.class.getDeclaredMethod("isFastStblEligible", Track.class,
        Atom.ContainerAtom.class);
    method.setAccessible(true);
    return (Boolean) method.invoke(null, track, atom);
  }

  private static TrackSampleTable parse(Track track, Atom.ContainerAtom atom, boolean fast)
      throws Exception {
    Method method = AtomParsers.class.getDeclaredMethod("parseStbl", Track.class,
        Atom.ContainerAtom.class, GaplessInfoHolder.class, boolean.class);
    method.setAccessible(true);
    return (TrackSampleTable) method.invoke(null, track, atom, new GaplessInfoHolder(), fast);
  }

  private static void assertTablesEqual(TrackSampleTable expected, TrackSampleTable actual) {
    assertThat(actual.offsets).isEqualTo(expected.offsets);
    assertThat(actual.sizes).isEqualTo(expected.sizes);
    assertThat(actual.timestampsUs).isEqualTo(expected.timestampsUs);
    assertThat(actual.flags).isEqualTo(expected.flags);
    assertThat(actual.maximumSize).isEqualTo(expected.maximumSize);
    assertThat(actual.durationUs).isEqualTo(expected.durationUs);
  }

  private static Track track(long[] edits, long[] mediaTimes) {
    return new Track(1, C.TRACK_TYPE_VIDEO, 1000, 1000, C.TIME_UNSET,
        new Format.Builder().setSampleMimeType("video/avc").build(), Track.TRANSFORMATION_NONE,
        null, 4, edits, mediaTimes);
  }

  private static Atom.ContainerAtom table(boolean compact) {
    Atom.ContainerAtom table = new Atom.ContainerAtom(Atom.TYPE_stbl, 0);
    if (compact) {
      table.add(atom(Atom.TYPE_stz2, 8, 4, 0x04050607));
    } else {
      table.add(atom(Atom.TYPE_stsz, 0, 4, 4, 5, 6, 7));
    }
    table.add(atom(Atom.TYPE_stco, 2, 100, 200));
    table.add(atom(Atom.TYPE_stsc, 1, 1, 2, 1));
    table.add(atom(Atom.TYPE_stts, 1, 4, 100));
    table.add(atom(Atom.TYPE_ctts, 3, 1, 100, 1, -100, 2, 0));
    table.add(atom(Atom.TYPE_stss, 2, 1, 3));
    return table;
  }

  private static Atom.LeafAtom atom(int type, int... values) {
    ByteBuffer bytes = ByteBuffer.allocate(12 + values.length * 4);
    bytes.putInt(bytes.capacity()).putInt(type).putInt(0);
    for (int value : values) {
      bytes.putInt(value);
    }
    return new Atom.LeafAtom(type, new ParsableByteArray(bytes.array()));
  }
}
