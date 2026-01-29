package fun.upup.musicfree.equalizerUtil.hook;

import android.content.Context;
import android.util.Log;

import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedClassDef;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedField;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedMethod;
import com.android.tools.smali.dexlib2.iface.Field;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableField;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction11x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction21c;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction22c;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction31t;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference;
import com.android.tools.smali.dexlib2.writer.builder.BuilderField;
import com.android.tools.smali.dexlib2.writer.builder.BuilderFieldPool;
import com.android.tools.smali.dexlib2.writer.builder.DexBuilder;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.DexClassLoader;

// 委托关系 BootClassLoader <- this Loader <- PathClassLoader <- baseAudioPlayerDexClassLoader
// this Loader 拦截目标类； baseAudioPlayerDexClassLoader 加载目标类
// this Loader 直接继承 DexClassLoader 可省略 baseAudioPlayerDexClassLoader
public class MediaSessionHookClassLoader extends ClassLoader{
    private Context context;
    private DexClassLoader baseAudioPlayerDexClassLoader = null;
    ArrayList<String> classesArrays = new ArrayList<>();
    public MediaSessionHookClassLoader(ClassLoader parent, Context currentContext) {
        super(parent); // 继承系统默认的 ClassLoader
        this.context = currentContext;
    }

    private void copyDex(String outClassPath) throws IOException {
        // 1.从Dex文件中读取BaseAudioPlayer字节码
        Log.i("FindClass", "dex out path : " + outClassPath);
        Context context = this.context.getApplicationContext();
        String apkPath = context.getPackageCodePath();
        File apkFile = new File(apkPath);
        ZipFile zipFile = new ZipFile(apkFile);
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            // ZipEntry zipEntry = zipFile.getEntry("classes.dex");
            ZipEntry zipEntry = entries.nextElement();
//                        Log.i("FindClass", zipEntry.getName());
            if (zipEntry.getName().startsWith("classes") && zipEntry.getName().endsWith(".dex")) {
                classesArrays.add(outClassPath + "MusicFree.app." + zipEntry.getName());
                InputStream is = zipFile.getInputStream(zipEntry);
                FileOutputStream fos = new FileOutputStream(new File(outClassPath + "MusicFree.app." + zipEntry.getName()));
                byte[] buf = new byte[1024];
                int len;
                while ((len = is.read(buf)) > 0) fos.write(buf, 0, len);
                fos.close();
                is.close();
            }
        }
    }


    // TODO: 2025/5/26 修改dex文件速度有点慢，容易ANR，需要多线程加速
    private void modifyDex(String outputDexPathname) throws IOException {
        for (String className : classesArrays) {
            boolean hasBaseAudioPlayerClass = false;
            DexBackedDexFile originDex = DexFileFactory.loadDexFile(className, null);
            DexPool dexPool = new DexPool(Opcodes.getDefault());

            for (DexBackedClassDef classDef : originDex.getClasses()) {
                if (classDef.getType().equals("Lcom/doublesymmetry/kotlinaudio/players/BaseAudioPlayer;")) {
                    Log.i(this.getClass().getName(), "发现 com.doublesymmetry.kotlinaudio.players.BaseAudioPlayer IN "+className);
                    hasBaseAudioPlayerClass = true;
                    ImmutableClassDef modifiedClass = modifyClass(classDef);    // 将目标类转换为可修改的 MutableClassDef
                    dexPool.internClass(modifiedClass);     // 将修改后的类添加到 DexPool
                } else {
                    dexPool.internClass(classDef);      // 非目标类直接加入 DexPool
                }
            }
            if (!hasBaseAudioPlayerClass) continue;

            // Write the modified dex file
            dexPool.writeTo(new FileDataStore(new File(outputDexPathname)));
            System.out.println("Modified dex file created at: " + outputDexPathname);
        }
        boolean b = new File(outputDexPathname).setReadOnly();
        Log.i("FindClass", "设置dex文件只读"+b);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (name.startsWith("com.doublesymmetry.kotlinaudio")){
            Log.i(this.getClass().getName(), "拦截 "+ name);
        }

        if (name.startsWith("com.doublesymmetry.kotlinaudio.R")){
            // 拒绝加载R类的委托

            // 由于dex分包机制，com.doublesymmetry.kotlinaudio.R和com.doublesymmetry.kotlinaudio.*
            // 不在同一dex文件，导致baseAudioPlayerDexClassLoader找不到R类，最终导致循环加载R类
            // 具体表现为
            // baseAudioPlayerDexClassLoader找不到R类，调用pathLoader.loadClass()加载R类，
            // pathLoader.loadClass()调用MediaSessionHookClassLoader.loadClass()加载R类，
            // MediaSessionHookClassLoader.loadClass()使用baseAudioPlayerDexClassLoader加载R类
            // ...
            // MediaSessionHookClassLoader.loadClass() 返回null可以直在第二步终止循环
            return null;
        }

        if (name.startsWith("com.doublesymmetry.kotlinaudio")) {
            try {
                String outputDexPath = context.getFilesDir().getAbsolutePath() + File.separator;
                String outputDexPathname = outputDexPath + "after-MusicFree.app.dex"; // Path to the modified dex file
                File modifiedDexFile = new File(outputDexPathname);

                // 如果修改后的dex文件已经存在则不再重新修改dex
                if (!modifiedDexFile.exists()) {
                    // 修改dex文件并保存到 outputDexPathname
                    copyDex(outputDexPath);

                    // 使用dexlib修改BaseAudioPlayer类
                    modifyDex(outputDexPathname);
                }
                if (baseAudioPlayerDexClassLoader == null) {
                    // 使用 DexClassLoader加载新的Dex
                    baseAudioPlayerDexClassLoader = new DexClassLoader(
                            outputDexPath + "after-MusicFree.app.dex",
                            null,
                            null,
                            this.getClass().getClassLoader() // 加载this类的loader是PathClassLoader
                    ) {
                        // 重写loadClass 破坏委托加载机制，
                        @Override
                        public Class<?> loadClass(String name) throws ClassNotFoundException {
                            Class<?> c = findLoadedClass(name);
                            if (c == null) {
                                try {
                                    // 仅加载 com.doublesymmetry.kotlinaudio.*
                                    if (name.startsWith("com.doublesymmetry.kotlinaudio"))
                                        c = findClass(name);
                                } catch (ClassNotFoundException e) {
                                    // 为了保证加载流程正常执行，需要捕捉异常
                                }
                            }
                            if (c == null) {
                                ClassLoader loader = getParent();
                                Log.i("FindClass","自定义 load class: 在修改的dex中没找到: " + name);
                                Log.i("FindClass","自定义 load class: 尝试通过父加载器加载: " + loader);
                                c = loader.loadClass(name);
                            } else {
                                Log.i("FindClass","自定义 load class: 在修改的dex中找到" + name + "，结果: " + c);
                            }

                            if (c == null) {
                                throw new ClassNotFoundException("Didn't find class \"" + name);
                            }
                            return c;
                        }
                    };
                }

                Log.i("FindClass", "自定义 load class: " + name);
                Class<?> targetClass = baseAudioPlayerDexClassLoader.loadClass(name);

                if(targetClass == null){
                    Log.e("FindClass", "自定义 load class error: " + name);
                } else {
                    return targetClass;
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        // DexClassLoader 加载类失败
        return super.loadClass(name, resolve);
    }

    // Modify a method
    public ImmutableClassDef modifyClass(DexBackedClassDef originalClass) {
        List<ImmutableField> immutableFields = new ArrayList<>();
        Iterable<? extends DexBackedField> fields = originalClass.getFields();
        ImmutableField field = null;
        for (Field f : fields) {
            field = ImmutableField.of(f);
            if ( f.getType().equals("!Landroid/support/v4/media/session/MediaSessionCompat;")) {
                ImmutableField modifiedField = new ImmutableField(
                        field.getDefiningClass(),
                        field.getName(),
                        field.getType(),
                        AccessFlags.PUBLIC.getValue() | AccessFlags.STATIC.getValue() | AccessFlags.FINAL.getValue(),
                        field.getInitialValue(),
                        field.getAnnotations(),
                        field.getHiddenApiRestrictions()
                );
                immutableFields.add(modifiedField);
                Log.i("ModifyClass", "修改后的 mediasession: " + modifiedField);
            } else {
                immutableFields.add(field);
            }
        }
        Log.i("ModifyClass", "修改后的 fields: " + immutableFields);

        // TODO: 2025/5/26 修改构造方法。在mediaSession被赋值之后，
        //  将对象保存到MainApplication.mediaSession中，供全局访问
        // final MainApplication app = (MainApplication) getApplication();
        // app.setMediaSession($MediaSession$)
        List<ImmutableMethod> immutableMethods = new ArrayList<>();
        Iterable<? extends DexBackedMethod> methods = originalClass.getMethods();
        ImmutableMethod method = null;
        for (Method m : methods) {
            method = ImmutableMethod.of(m);
            if("<init>".equals(m.getName())){
                System.out.println("FIND----------------- INIT FUNC: BaseAudioPlayer -----");

                MethodImplementation originMethodImpl = m.getImplementation();
                ImmutableMethodImplementation modifiedImpl = insertInstruction(originMethodImpl);

                System.out.println("originMethodImpl: " + originMethodImpl);
                System.out.println("modifiedImpl: " + modifiedImpl);
                System.out.println(originMethodImpl.getRegisterCount());
                System.out.println(originMethodImpl.getInstructions());

                ImmutableMethod modifiedMethod = new ImmutableMethod(
                        method.getDefiningClass(),
                        method.getName(),
                        method.getParameters(),
                        method.getReturnType(),
                        method.getAccessFlags(),
                        method.getAnnotations(),
                        method.getHiddenApiRestrictions(),
                        modifiedImpl
                );
                immutableMethods.add(modifiedMethod);
            } else {
                immutableMethods.add(method);
            }
        }

        return new ImmutableClassDef(
                originalClass.getType(),
                originalClass.getAccessFlags(),
                originalClass.getSuperclass(),
                originalClass.getInterfaces(),
                originalClass.getSourceFile(),
                originalClass.getAnnotations(),
                immutableFields,
                immutableMethods
        );
    }

    private ImmutableMethodImplementation insertInstruction(MethodImplementation methodImplementation){
        Iterable<? extends Instruction> instructions = methodImplementation.getInstructions();
        List<ImmutableInstruction> iis = new ArrayList<>();
        instructions.forEach((Consumer<Instruction>) instruction -> {
            iis.add(ImmutableInstruction.of(instruction));
        });

        // I-35c
        ImmutableInstruction35c getApplicationContext =
                new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 4,
                        0, 0, 0, 0,
                        new ImmutableMethodReference(
                                "Landroid/content/Context;",
                                "getApplicationContext",
                                new ArrayList<String>(),
                                "Landroid/content/Context;")
                );

        // I-11x
        ImmutableInstruction11x moveResult =
                new ImmutableInstruction11x(Opcode.MOVE_RESULT_OBJECT, 5);

        // I-21c
        ImmutableInstruction21c transClass =
                new ImmutableInstruction21c(Opcode.CHECK_CAST, 5,
                        new ImmutableTypeReference("Lfun/upup/musicfree/MainApplication;")
                );

        // I-35c
        ArrayList<String> params = new ArrayList<>();
        params.add("Landroid/support/v4/media/session/MediaSessionCompat;");
        ImmutableInstruction35c setMediaSessionCompat =
                new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL,2, 5,
                        0,0,0,0,
                        new ImmutableMethodReference(
                                "Lfun/upup/musicfree/MainApplication;",
                                "setMediaSessionCompat",
                                params,
                                "V")
                );

        // 添加 nop 指令强制满足4字节对齐，避免出现switch对不齐的异常
        ImmutableInstruction10x nop = new ImmutableInstruction10x(Opcode.NOP);

        iis.add(40, getApplicationContext);
        iis.add(41, moveResult);
        iis.add(42, transClass);
        iis.add(43, setMediaSessionCompat);
        iis.add(44, nop);

        ImmutableInstruction22c getContext =
                new ImmutableInstruction22c(Opcode.IGET_OBJECT, 1, 11,
                        new ImmutableFieldReference(
                                "Lcom/doublesymmetry/kotlinaudio/players/BaseAudioPlayer;",
                                "context",
                                "Landroid/content/Context;"
                        ));

        // I-35c
        ImmutableInstruction35c getApplicationContext2 =
                new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 1,
                        0, 0, 0, 0,
                        new ImmutableMethodReference(
                                "Landroid/content/Context;",
                                "getApplicationContext",
                                new ArrayList<String>(),
                                "Landroid/content/Context;")
                );

        // I-11x
        ImmutableInstruction11x moveResult2 = new ImmutableInstruction11x(Opcode.MOVE_RESULT_OBJECT, 5);

        // I-21c
        ImmutableInstruction21c transClass2 =
                new ImmutableInstruction21c(Opcode.CHECK_CAST, 5,
                        new ImmutableTypeReference("Lfun/upup/musicfree/MainApplication;")
                );

        // I-35c
        ArrayList<String> params2 = new ArrayList<>();
        params2.add("Lcom/google/android/exoplayer2/ExoPlayer;");
        ImmutableInstruction35c setExoPlayer =
                new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL,2, 5,
                        0,0,0,0,
                        new ImmutableMethodReference(
                                "Lfun/upup/musicfree/MainApplication;",
                                "setExoPlayer",
                                params2,
                                "V")
                );

        iis.add(98, getContext);
        iis.add(99, getApplicationContext2);
        iis.add(100, moveResult2);
        iis.add(101, transClass2);
        iis.add(102, setExoPlayer);
        iis.add(103, nop);

        // 在p_switch到p_switch_data之间添加了24字节数据，所以p_switch指令寻址偏移量加 12
        ImmutableInstruction31t packed_switch = (ImmutableInstruction31t) iis.remove(71);
        ImmutableInstruction31t newPackedSwitch = new ImmutableInstruction31t(
                packed_switch.getOpcode(),
                packed_switch.getRegisterA(),
                packed_switch.getCodeOffset() + 12);
        iis.add(71, newPackedSwitch);

        return new ImmutableMethodImplementation(
                methodImplementation.getRegisterCount(),
                iis,
                methodImplementation.getTryBlocks(),
                methodImplementation.getDebugItems()
        );
    }

    /* will be inserted into BaseAudioPlayerClass
     *
     * # need to be added
     *   invoke-virtual {v4}, Landroid/content/Context;->getApplicationContext()Landroid/content/Context;
     *
     *   move-result-object v5
     *
     *   check-cast v5, Lfun/upup/musicfree/MainApplication;
     *
     *   invoke-virtual {v5, v0}, Lfun/upup/musicfree/MainApplication;->setMediaSessionCompat(Landroid.support.v4.media.session.MediaSessionCompat;)V
     *
     *   nop
     *
     * # translate to instructions
     * # with Dalvik instructions document https://source.android.com/docs/core/runtime/dalvik-bytecode?hl=zh-cn
     *   I-35c - 6 bytes
     *   I-11x - 2 bytes
     *   I-21c - 4 bytes
     *   I-35c - 6 bytes
     *   I-10x - 2 bytes  | total insert 20 bytes
     *
     * # Decompile
     *   Context context2 = this.context;
     *   context2.getApplicationContext().setMediaSessionCompat(mediaSessionCompat);
     */
     /*
     * # need to be added in another position for ExoPlayer
     * # position:
     *     iput-object v0, p0, Lcom/doublesymmetry/kotlinaudio/players/BaseAudioPlayer;->exoPlayer:Lcom/google/android/exoplayer2/ExoPlayer;
     *
     * # smali syntax: v0 v1 v5
     *     iget-object v1, p0 Landroid/content/Context;->getApplicationContext()Landroid/content/Context;
     *
     *     invoke-virtual {v1}, Landroid/content/Context;->getApplicationContext()Landroid/content/Context;
     *
     *     move-result-object v5
     *
     *     check-cast v5, Lfun/upup/musicfree/MainApplication;
     *
     *     invoke-virtual {v5, v0}, Lfun/upup/musicfree/MainApplication;->setExoPlayer(Lcom/google/android/exoplayer2/ExoPlayer)V
     * # trans to instruction
     *     I-22c - format 4 bytes
     *     I-35c - format 6 bytes
     *     I-11x - format 2 bytes
     *     I-21c - format 4 bytes
     *     I-35c - format 6 bytes | total 22B |
     * # Decompile
     *   this.context.getApplicationContext().setExoPlayer(build);  # build is object of exoPlayer
     */

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        // 默认处理
        return super.findClass(name);
    }
}
