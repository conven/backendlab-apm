package com.backendlab.apm.ide;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProjectPackagesTest {
    @TempDir
    Path tmp;

    private void src(String rel) throws Exception {
        Path f = tmp.resolve(rel);
        Files.createDirectories(f.getParent());
        Files.writeString(f, "class X {}");
    }

    @Test
    void findsBranchingPackageUnderSingleChain() throws Exception {
        src("a/src/main/java/com/example/shop/web/ItemController.java");
        src("a/src/main/java/com/example/shop/dao/ItemDao.java");
        src("b/src/main/java/org/acme/batch/Job.java");
        src("c/src/main/java/sample/Main.java");
        src("c/src/main/java/sample/service/ItemService.java");
        List<String> pkgs = ProjectPackages.fromSourceRoots(List.of(
                tmp.resolve("a/src/main/java"), tmp.resolve("b/src/main/java"), tmp.resolve("c/src/main/java"), tmp.resolve("missing")));
        assertEquals(List.of("com.example.shop", "org.acme.batch", "sample"), pkgs);
    }

    @Test
    void skipsFrameworkAndNestedAndBadNames() {
        assertEquals(List.of("com.a"), ProjectPackages.finish(List.of("com.a", "com.a.b", "org.springframework.x", "java.util")));
        assertEquals(List.of("com.a.dao", "com.b"), ProjectPackages.parse(" com.a.dao, com.b.*;  bad-name ;com.a.dao "));
        assertEquals("com.a;com.b", ProjectPackages.agentValue(List.of("com.b", "com.a"), List.of("com.a.x")));
    }

    @Test
    void agentArgsFollowSettings() {
        ApmSettings.State s = new ApmSettings.State();
        s.packages = "com.extra";
        assertEquals("name=web,packages=com.extra", ApmProgramPatcher.agentArgs("web", s, List.of()));
        s.bind = false;
        s.flow = false;
        assertEquals("name=web,bind=false,flow=false", ApmProgramPatcher.agentArgs("web", s, List.of()));
    }

    @Test
    void gradleServerTasks() {
        assertEquals(":app:bootRun", GradleRunNotice.serverTask(List.of("clean", ":app:bootRun")));
        assertEquals("appRun", GradleRunNotice.serverTask(List.of("appRun")));
        assertNull(GradleRunNotice.serverTask(List.of("build", "test")));
    }
}
