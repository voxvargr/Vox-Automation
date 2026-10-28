import com.android.tools.smali.baksmali.Baksmali;
import com.android.tools.smali.baksmali.BaksmaliOptions;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import java.io.File;

public class DisassembleApk {
    public static void main(String[] args) throws Exception {
        var container = DexFileFactory.loadDexContainer(new File(args[0]), Opcodes.getDefault());
        var options = new BaksmaliOptions();
        options.debugInfo = false;
        for (var name : container.getDexEntryNames()) {
            var dex = container.getEntry(name).getDexFile();
            if (!Baksmali.disassembleDexFile(dex, new File(args[1], name), 2, options)) {
                throw new IllegalStateException("Disassembly failed: " + name);
            }
            System.out.println(name + ": " + dex.getClasses().size() + " classes");
        }
    }
}
