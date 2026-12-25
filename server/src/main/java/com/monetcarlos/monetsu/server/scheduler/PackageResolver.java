package com.monetcarlos.monetsu.server.scheduler;

import java.util.List;

@FunctionalInterface
public interface PackageResolver {
    List<String> packagesForUid(int uid);
}
