package dev.voxvargr.automation;

import java.nio.charset.StandardCharsets;

/** Pure parent-folder scoping rules for recursive SAF call-recording scans. */
final class CallTranscriptFolderRules {
    // SAF document IDs are provider-defined and opaque. Bound them before retaining keys in memory.
    static final int MAX_PARENT_DOCUMENT_ID_BYTES = 16 * 1024;

    private CallTranscriptFolderRules() { }

    static String scopedNameKey(String parentDocumentId, String name) {
        String parent = requireParentDocumentId(parentDocumentId);
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Document display name is empty");
        }
        // The length prefix keeps arbitrary ':' and path-like text in an opaque ID unambiguous.
        return parent.length() + ":" + parent + ":" + CallTranscriptProtocol.normalizedName(name);
    }

    static String scopedStemKey(String parentDocumentId, String audioName) {
        return scopedNameKey(parentDocumentId, CallTranscriptProtocol.stem(audioName));
    }

    static String requireParentDocumentId(String parentDocumentId) {
        if (parentDocumentId == null || parentDocumentId.isEmpty()
                || parentDocumentId.indexOf('\0') >= 0
                || parentDocumentId.length() > MAX_PARENT_DOCUMENT_ID_BYTES
                || parentDocumentId.getBytes(StandardCharsets.UTF_8).length
                > MAX_PARENT_DOCUMENT_ID_BYTES) {
            throw new IllegalArgumentException("Parent document identity is invalid or too large");
        }
        return parentDocumentId;
    }
}
