// SPDX-License-Identifier: GPL-3.0-or-later
// +PLUS AI upstream Binder contract, plus-for-grapheneos/plus, ai/src/main/aidl.
package app.plusos.ai;
oneway interface IAiCallback {
    void onReady(String infoJson);
    void onToken(String text);
    void onResult(String resultJson);
    void onError(String code, String message);
}
