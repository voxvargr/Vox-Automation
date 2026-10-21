package dev.voxvargr.automation;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.junit.Assert.*;

public class TransferRulesTest {
    @Test public void untrustedNamesCannotEscapeStorage() {
        assertEquals(".._secret_file", TransferRules.safeName("../secret\\file"));
        assertEquals("shared-file", TransferRules.safeName(".."));
        assertEquals("shared-file", TransferRules.safeName(null));
        assertFalse(TransferRules.safeName("a\nb").contains("\n"));
    }
    @Test public void utf8NamesStayWithinUpstreamByteLimit() {
        String name = TransferRules.safeName("🐺".repeat(300));
        assertTrue(name.getBytes(StandardCharsets.UTF_8).length <= 200);
        assertFalse(Character.isHighSurrogate(name.charAt(name.length() - 1)));
    }
    @Test public void repeatedSendsUseSeparateExportGenerations() {
        String first = TransferRules.exportName("notes.txt", "12345678-aaaa-0000-0000-000000000000");
        String second = TransferRules.exportName("notes.txt", "12345678-bbbb-0000-0000-000000000000");
        assertNotEquals(first, second); assertTrue(first.endsWith(".txt"));
    }
    @Test public void shareDeduplicationIsWithinEachIntentOnly() {
        assertEquals(Arrays.asList("content://a", "content://b"), TransferRules.uniqueReferences(Arrays.asList("content://a", "content://a", "content://b")));
        assertEquals(Arrays.asList("content://a"), TransferRules.uniqueReferences(Arrays.asList("content://a")));
    }
    @Test public void retryDoesNotIncludeAcceptedOrCanceledMembers() {
        assertTrue(TransferRules.canRetryOutgoing("failed"));
        assertTrue(TransferRules.canRetryOutgoing("uncertain"));
        for (String state : Arrays.asList("accepted", "canceled", "sending", "ready", "draft")) assertFalse(state, TransferRules.canRetryOutgoing(state));
    }
    @Test public void partialIncomingIsNeverOfferedAsCompleteExport() {
        for (String state : Arrays.asList("receiving", "interrupted", "failed", "saved")) assertFalse(state, TransferRules.canSaveIncoming(state));
        for (String state : Arrays.asList("received", "waiting_save", "saving")) assertTrue(state, TransferRules.canSaveIncoming(state));
    }
}
