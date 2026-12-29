// SPDX-License-Identifier: GPL-3.0-or-later
// +PLUS AI upstream Binder contract, plus-for-grapheneos/plus, ai/src/main/aidl.
package app.plusos.ai;
import app.plusos.ai.IAiCallback;
interface IAiService {
    String models();
    void prepare(String modelId, String backend, IAiCallback cb);
    void generate(String requestJson, IAiCallback cb);
    void cancel();
    void release();
}
