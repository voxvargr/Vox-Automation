package dev.voxvargr.automation;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;

public final class CallTranscriptFolderRulesTest {
    @Test public void sameStemInDifferentParentsIsIndependent() {
        String first = CallTranscriptFolderRules.scopedStemKey("calls:2026/10/29/a", "Call 01.ogg");
        String second = CallTranscriptFolderRules.scopedStemKey("calls:2026/10/29/b", "Call 01.opus");

        assertNotEquals(first, second);
    }

    @Test public void sameNormalizedStemInOneParentConflictsAcrossAudioFormats() {
        String ogg = CallTranscriptFolderRules.scopedStemKey("calls:today", "Call 01.OGG");
        String oga = CallTranscriptFolderRules.scopedStemKey("calls:today", "call 01.oga");
        String opus = CallTranscriptFolderRules.scopedStemKey("calls:today", "call 01.opus");

        assertEquals(ogg, oga);
        assertEquals(ogg, opus);
    }

    @Test public void sidecarNamesAreScopedToTheirImmediateParent() {
        String audioParent = CallTranscriptFolderRules.scopedNameKey("calls:a", "Call 01.TXT");
        String sameParent = CallTranscriptFolderRules.scopedNameKey("calls:a", "call 01.txt");
        String otherParent = CallTranscriptFolderRules.scopedNameKey("calls:b", "call 01.txt");

        assertEquals(audioParent, sameParent);
        assertNotEquals(audioParent, otherParent);
    }

    @Test public void lengthPrefixKeepsOpaqueParentIdentifiersUnambiguous() {
        String shortParent = CallTranscriptFolderRules.scopedNameKey("a", "b:c.txt");
        String longerParent = CallTranscriptFolderRules.scopedNameKey("a:b", "c.txt");

        assertNotEquals(shortParent, longerParent);
    }

    @Test public void parentDocumentIdentityIsRequiredNulFreeAndUtf8Bounded() {
        int limit = CallTranscriptFolderRules.MAX_PARENT_DOCUMENT_ID_BYTES;
        CallTranscriptFolderRules.scopedNameKey("x".repeat(limit), "call.txt");
        CallTranscriptFolderRules.scopedNameKey("é".repeat(limit / 2), "call.txt");

        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptFolderRules.scopedNameKey(null, "call.txt"));
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptFolderRules.scopedNameKey("", "call.txt"));
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptFolderRules.scopedNameKey("calls\0child", "call.txt"));
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptFolderRules.scopedNameKey("x".repeat(limit + 1), "call.txt"));
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptFolderRules.scopedNameKey("é".repeat(limit / 2 + 1), "call.txt"));
    }

    @Test public void displayNameMustBePresentAndStemMustBeSupportedAudio() {
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptFolderRules.scopedNameKey("calls", null));
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptFolderRules.scopedNameKey("calls", ""));
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptFolderRules.scopedStemKey("calls", "call.txt"));
    }
}
