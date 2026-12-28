package com.eclipseware.imnotcheatingyouare.client.inject;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;

public final class ClientPack implements PackResources {
    private static final String NAMESPACE = "imnotcheatingyouare";

    private final PackLocationInfo location =
            new PackLocationInfo(NAMESPACE, Component.literal("Marlow Client"), PackSource.BUILT_IN, Optional.empty());

    private ClientPack() {
    }

    public static List<PackResources> addTo(List<PackResources> packs) {
        if (!Boot.injected()) {
            return packs;
        }
        List<PackResources> all = new ArrayList<>(packs);
        all.add(new ClientPack());
        return all;
    }

    private static Map<String, byte[]> files() {
        return ((MemoryLoader) ClientPack.class.getClassLoader()).files();
    }

    @Override
    public IoSupplier<InputStream> getRootResource(String... path) {
        return null;
    }

    @Override
    public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
        byte[] body = type == PackType.CLIENT_RESOURCES
                ? files().get("assets/" + id.getNamespace() + "/" + id.getPath()) : null;
        return body == null ? null : () -> new ByteArrayInputStream(body);
    }

    @Override
    public void listResources(PackType type, String namespace, String folder, ResourceOutput output) {
        if (type != PackType.CLIENT_RESOURCES || !namespace.equals(NAMESPACE)) {
            return;
        }
        String root = "assets/" + NAMESPACE + "/";
        files().forEach((name, body) -> {
            if (name.startsWith(root + folder + "/")) {
                Identifier id = Identifier.tryBuild(NAMESPACE, name.substring(root.length()));
                if (id != null) {
                    output.accept(id, () -> new ByteArrayInputStream(body));
                }
            }
        });
    }

    @Override
    public Set<String> getNamespaces(PackType type) {
        return type == PackType.CLIENT_RESOURCES ? Set.of(NAMESPACE) : Set.of();
    }

    @Override
    public <T> T getMetadataSection(MetadataSectionType<T> type) {
        return null;
    }

    @Override
    public PackLocationInfo location() {
        return location;
    }

    @Override
    public void close() {
    }
}
