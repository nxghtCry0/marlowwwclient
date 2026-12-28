package com.eclipseware.imnotcheatingyouare.client.inject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.Vector;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class MemoryLoader extends ClassLoader {
    private final Map<String, byte[]> files = new HashMap<>();

    private MemoryLoader(ClassLoader game) {
        super(game);
    }

    public static ClassLoader open(ClassLoader game, byte[] classes, byte[] common) throws IOException {
        MemoryLoader loader = new MemoryLoader(game);
        loader.read(classes);
        loader.read(common);
        return loader;
    }

    private void read(byte[] jar) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (!entry.isDirectory()) {
                    files.put(entry.getName(), zip.readAllBytes());
                }
            }
        }
    }

    public Map<String, byte[]> files() {
        return files;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (name.equals(MemoryLoader.class.getName())) {
            return MemoryLoader.class;
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                byte[] body = files.get(name.replace('.', '/') + ".class");
                if (body == null) {
                    return super.loadClass(name, resolve);
                }
                loaded = defineClass(name, body, 0, body.length);
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    @Override
    public URL getResource(String name) {
        URL own = findResource(name);
        return own != null ? own : super.getResource(name);
    }

    @Override
    protected URL findResource(String name) {
        byte[] body = files.get(name);
        if (body == null) {
            return null;
        }
        try {
            return URL.of(URI.create("memory:/" + name), new URLStreamHandler() {
                @Override
                protected URLConnection openConnection(URL url) {
                    return new URLConnection(url) {
                        @Override
                        public void connect() {
                        }

                        @Override
                        public InputStream getInputStream() {
                            return new ByteArrayInputStream(body);
                        }
                    };
                }
            });
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected Enumeration<URL> findResources(String name) {
        Vector<URL> found = new Vector<>();
        URL own = findResource(name);
        if (own != null) {
            found.add(own);
        }
        return found.elements();
    }
}
