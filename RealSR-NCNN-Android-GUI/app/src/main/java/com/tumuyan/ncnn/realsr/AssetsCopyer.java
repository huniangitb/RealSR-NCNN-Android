package com.tumuyan.ncnn.realsr;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import android.content.Context;
import android.content.res.AssetManager;
import android.text.TextUtils;
import android.util.Log;

public class AssetsCopyer {

    private static final String TAG = "AssetsCopyer";

    /**
     * 把 assets 目录递归释放到 releaseDir。
     *
     * @return true 表示**全部**文件都写入成功(或按 skipExistFile 跳过); 任一文件失败返回 false,
     *         由调用方决定是否记录版本号(失败则下次启动重试)。已成功的文件在 skipExistFile=true
     *         时会被跳过, 因此重试只补缺失部分, 不会重拷整个 assets。
     */
    public static boolean releaseAssets(Context context, String assetsDir,
                                       String releaseDir, Boolean skipExistFile) {

        if (TextUtils.isEmpty(releaseDir)) {
            return false;
        }

        releaseDir = releaseDir.replaceFirst("/+$", "");

        if (TextUtils.isEmpty(assetsDir) || assetsDir.equals("/")) {
            assetsDir = "";
        } else {
            assetsDir = assetsDir.replaceFirst("/+$", "");
        }

        boolean skip = Boolean.TRUE.equals(skipExistFile);
        AssetManager assets = context.getAssets();
        boolean allOk = true;
        try {
            String[] fileNames = assets.list(assetsDir);//只能获取到文件(夹)名,所以还得判断是文件夹还是文件
            if (fileNames.length > 0) {// is dir
                for (String name : fileNames) {
                    if (!TextUtils.isEmpty(assetsDir)) {
                        name = assetsDir + File.separator + name;//补全assets资源路径
                    }
                    String[] childNames = assets.list(name);//判断是文件还是文件夹
                    if (!TextUtils.isEmpty(name) && childNames.length > 0) {
                        checkFolderExists(releaseDir + File.separator + name);
                        // 递归: 资源名自带全路径, 故递归时不改变目标目录
                        if (!releaseAssets(context, name, releaseDir, skip)) {
                            allOk = false;
                        }
                    } else {
                        InputStream is = assets.open(name);
                        if (!writeFile(releaseDir + File.separator + name, is, skip)) {
                            allOk = false;
                        }
                    }
                }
            } else {// is file
                InputStream is = assets.open(assetsDir);
                if (!writeFile(releaseDir + File.separator + assetsDir, is, skip)) {
                    allOk = false;
                }
            }

        } catch (Exception e) {
            e.printStackTrace();
            Log.e(TAG, "releaseAssets failed: " + e.getMessage());
            allOk = false;
        }
        return allOk;
    }

    /**
     * 原子写入: 先写 &lt;fileName&gt;.tmp, 成功后 delete+rename 覆盖目标。
     * 中途失败(空间不足 / IO 错误 / 进程被杀)不会留下半截文件, 也不会先删掉可用的旧文件
     * (旧实现是先 delete 再写, 失败即丢失原文件)。
     *
     * @return 写入(或按 skipExistFile 跳过)成功返回 true
     */
    private static boolean writeFile(String fileName, InputStream in, boolean skipExistFile) {
        File file = new File(fileName);
        if (file.exists() && skipExistFile) {
            Log.d(TAG, "skip file: " + fileName);
            closeQuietly(in);
            return true;
        }
        File tmp = new File(fileName + ".tmp");
        OutputStream os = null;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("mkdirs failed: " + parent);
            }
            os = new FileOutputStream(tmp);
            byte[] buffer = new byte[4112];
            int read;
            while ((read = in.read(buffer)) != -1) {
                os.write(buffer, 0, read);
            }
            os.flush();
            os.close();
            os = null;
            if (file.exists() && !file.delete()) {
                throw new IOException("delete stale file failed: " + file);
            }
            if (!tmp.renameTo(file)) {
                throw new IOException("rename failed: " + tmp + " -> " + file);
            }
            Log.d(TAG, "copyed file: " + fileName);
            return true;
        } catch (IOException e) {
            e.printStackTrace();
            Log.e(TAG, "writeFile failed: " + fileName + " (" + e.getMessage() + ")");
            return false;
        } finally {
            closeQuietly(os);
            closeQuietly(in);
            if (tmp.exists() && !tmp.delete()) {
                // 失败残留(含 rename 失败): 清理, 避免下次启动误判为"已存在"
                Log.w(TAG, "delete tmp failed: " + tmp);
            }
        }
    }

    private static void closeQuietly(Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }

    private static void checkFolderExists(String path) {
        File file = new File(path);
        if ((file.exists() && !file.isDirectory()) || !file.exists()) {
            file.mkdirs();
        }
    }
}
