package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public final class PluginClassLoader extends URLClassLoader {
    private static final String API_PREFIX = "com.zhiyong.HuJing.AetherEvolve.plugin.api.";

    public PluginClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (isPlatformOrApi(name)) {
            return super.loadClass(name, resolve);
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> found = findLoadedClass(name);
            if (found == null) {
                found = findClass(name);
            }
            if (resolve) {
                resolveClass(found);
            }
            return found;
        }
    }

    private boolean isPlatformOrApi(String name) {
        return name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("jdk.")
                || name.startsWith("com.sun.")
                || name.startsWith("sun.")
                || name.startsWith("org.w3c.")
                || name.startsWith("org.xml.")
                || name.startsWith(API_PREFIX);
    }
}
