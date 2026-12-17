package com.backendlab.apm.agent;

import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.pool.TypePool;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * 클래스로더별 타입 정보 캐시. 없으면 클래스마다 상위 타입의 클래스 파일을 jar 에서 다시 읽는다.
 * 클래스로더는 약하게(재배포 시 해제), 타입 정보는 소프트 참조로(메모리가 모자라면 해제) 둔다.
 */
final class TypeCache extends AgentBuilder.PoolStrategy.WithTypePoolCache {
    private final Map<ClassLoader, TypePool.CacheProvider> byLoader = new WeakHashMap<ClassLoader, TypePool.CacheProvider>();
    private final TypePool.CacheProvider bootstrap = new TypePool.CacheProvider.Simple.UsingSoftReference();

    TypeCache() {
        super(TypePool.Default.ReaderMode.FAST);
    }

    @Override
    protected TypePool.CacheProvider locate(ClassLoader loader) {
        if (loader == null) {
            return bootstrap;
        }
        synchronized (byLoader) {
            TypePool.CacheProvider p = byLoader.get(loader);
            if (p == null) {
                p = new TypePool.CacheProvider.Simple.UsingSoftReference();
                byLoader.put(loader, p);
            }
            return p;
        }
    }
}
