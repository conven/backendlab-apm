package com.backendlab.apm.ide;

import com.backendlab.apm.server.Opener;
import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.Navigatable;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 화면에서 누른 mapper ID 와 메서드를 열린 프로젝트에서 찾아 에디터로 연다. */
final class IdeOpener implements Opener {
    private static final Pattern RES_IN_BRACKETS = Pattern.compile("\\[(.+)]");
    /** 프로젝트에 XML 이 아주 많아도 화면 응답이 늦지 않게 내용을 읽는 파일 수를 제한한다 */
    private static final int MAX_XML_SCAN = 5000;

    private record Target(Project project, VirtualFile file, int offset, Navigatable psi) {
    }

    @Override
    public boolean openMapper(String id, String resource) {
        int dot = id.lastIndexOf('.');
        if (dot <= 0) return false;
        String ns = id.substring(0, dot), raw = id.substring(dot + 1);
        int bang = raw.indexOf('!'); // <selectKey> 는 "insertItem!selectKey" 로 기록된다
        String stmt = bang > 0 ? raw.substring(0, bang) : raw;
        // 어노테이션 mapper 는 resource 가 "a/b/ItemMapper.java (best guess)" 다. 인터페이스 메서드로 간다
        if (resource != null && resource.contains(".java")) return openMethod(ns, stmt);
        Target t = find(p -> findMapper(p, ns, stmt, resource));
        if (t == null) return openMethod(ns, stmt); // XML 을 못 찾으면 mapper 인터페이스라도 연다
        navigate(t);
        return true;
    }

    @Override
    public String language() {
        return ApmBundle.language();
    }

    @Override
    public boolean hideValues() {
        return ApmSettings.current().hideValues;
    }

    @Override
    public boolean openMethod(String type, String method) {
        Target t = find(p -> findMethod(p, type, method));
        if (t == null) return false;
        navigate(t);
        return true;
    }

    @Override
    public boolean openLine(String type, String method, int line) {
        Target t = find(p -> findLine(p, type, line));
        if (t == null) return openMethod(type, method); // 소스가 없는 라이브러리 클래스 등
        navigate(t);
        return true;
    }

    private interface Finder {
        Target find(Project p) throws IOException;
    }

    private static Target find(Finder f) {
        for (Project p : ProjectManager.getInstance().getOpenProjects()) {
            if (p.isDisposed() || DumbService.isDumb(p)) continue; // 인덱싱 중이면 찾지 않는다
            Target t = ApplicationManager.getApplication().runReadAction((Computable<Target>) () -> {
                try {
                    return f.find(p);
                } catch (IOException e) {
                    return null;
                }
            });
            if (t != null) return t;
        }
        return null;
    }

    private static void navigate(Target t) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (t.project().isDisposed()) return;
            if (t.psi() != null) t.psi().navigate(true);
            else new OpenFileDescriptor(t.project(), t.file(), t.offset()).navigate(true);
            ProjectUtil.focusProjectWindow(t.project(), true);
        });
    }

    private static Target findMapper(Project p, String ns, String stmt, String resource) throws IOException {
        GlobalSearchScope scope = GlobalSearchScope.projectScope(p);
        List<VirtualFile> candidates = new ArrayList<>();
        String rel = resourcePath(resource);
        if (rel != null) {
            String name = rel.substring(Math.max(rel.lastIndexOf('/'), rel.lastIndexOf('\\')) + 1);
            String tail = rel.replace('\\', '/');
            for (VirtualFile f : FilenameIndex.getVirtualFilesByName(name, scope)) {
                if (f.getPath().endsWith(tail) || f.getPath().endsWith("/" + name)) candidates.add(f);
            }
            candidates.sort((a, b) -> Boolean.compare(!a.getPath().contains("/src/"), !b.getPath().contains("/src/")));
            // 절대 경로는 보통 빌드 결과(target/classes)의 복사본이라 프로젝트 소스를 먼저 본다
            VirtualFile abs = LocalFileSystem.getInstance().findFileByPath(tail);
            if (abs != null) candidates.add(abs);
        }
        // 쿼리 id 까지 맞는 파일을 먼저 찾는다. namespace 만 맞는 파일(오래된 복사본 등)은 마지막에 연다
        Target nsOnly = null;
        for (VirtualFile f : candidates) {
            Target t = statementIn(p, f, ns, stmt);
            if (t == null) continue;
            if (t.offset() >= 0) return t;
            if (nsOnly == null) nsOnly = t;
        }
        // resource 로 못 찾으면 namespace 로 찾는다
        Collection<VirtualFile> xmls = FilenameIndex.getAllFilesByExt(p, "xml", scope);
        int n = 0;
        for (VirtualFile f : xmls) {
            if (candidates.contains(f)) continue;
            if (++n > MAX_XML_SCAN) break;
            Target t = statementIn(p, f, ns, stmt);
            if (t == null) continue;
            if (t.offset() >= 0) return t;
            if (nsOnly == null) nsOnly = t;
        }
        return nsOnly == null ? null : new Target(p, nsOnly.file(), -nsOnly.offset() - 1, null);
    }

    /** "file [C:\a\ItemMapper.xml]", "class path resource [a/ItemMapper.xml]", "a/ItemMapper.xml" 에서 경로만 꺼낸다. */
    static String resourcePath(String resource) {
        if (resource == null || resource.isBlank()) return null;
        Matcher m = RES_IN_BRACKETS.matcher(resource);
        String path = m.find() ? m.group(1) : resource.trim();
        if (path.startsWith("URL [")) path = path.substring(5);
        int jar = path.indexOf("!/");
        if (jar >= 0) path = path.substring(jar + 2);
        if (path.startsWith("file:")) path = path.substring(5);
        return path.endsWith(".xml") ? path : null;
    }

    private static Target statementIn(Project p, VirtualFile f, String ns, String stmt) throws IOException {
        if (f.isDirectory() || f.getLength() > 5_000_000) return null;
        int at = statementOffset(editorText(f), ns, stmt);
        if (at == NOT_FOUND) return null;
        return new Target(p, f, at, null); // 음수면 namespace 만 맞은 것(-(mapper 위치) - 1)
    }

    /**
     * 편집기 기준 글자 위치를 계산하려고 문서와 같은 텍스트를 쓴다.
     * 편집기는 줄바꿈을 \n 으로 바꿔 들고 있어서 CRLF 파일의 원본 위치로 이동하면 줄 수만큼 뒤로 밀린다.
     * 열려 있는 파일은 저장 안 한 수정까지 반영된 문서를 쓴다.
     */
    private static String editorText(VirtualFile f) throws IOException {
        Document doc = FileDocumentManager.getInstance().getCachedDocument(f);
        return doc != null ? doc.getText() : StringUtil.convertLineSeparators(VfsUtilCore.loadText(f));
    }

    static final int NOT_FOUND = Integer.MIN_VALUE;

    /**
     * namespace 가 맞는 mapper XML 에서 id 가 stmt 인 태그의 위치.
     * namespace 가 다르면 {@link #NOT_FOUND}, namespace 만 맞으면 -(mapper 태그 위치) - 1.
     */
    static int statementOffset(String text, String ns, String stmt) {
        Matcher nsm = Pattern.compile("<mapper\\b[^>]*\\bnamespace\\s*=\\s*[\"']" + Pattern.quote(ns) + "[\"']").matcher(text);
        if (!nsm.find()) return NOT_FOUND;
        Matcher sm = Pattern.compile("<(select|insert|update|delete|sql)\\b[^>]*\\bid\\s*=\\s*[\"']" + Pattern.quote(stmt) + "[\"']")
                .matcher(text);
        return sm.find(nsm.start()) ? sm.start() : -nsm.start() - 1;
    }

    private static Target findMethod(Project p, String type, String method) {
        JavaPsiFacade jpf = JavaPsiFacade.getInstance(p);
        String fqn = type.replace('$', '.');
        PsiClass cls = jpf.findClass(fqn, GlobalSearchScope.projectScope(p));
        if (cls == null) cls = jpf.findClass(fqn, GlobalSearchScope.allScope(p));
        if (cls == null) return null;
        PsiMethod[] ms = "<init>".equals(method) ? cls.getConstructors() : cls.findMethodsByName(method, true);
        Navigatable nav = ms.length > 0 ? ms[0] : cls;
        return new Target(p, null, 0, nav);
    }

    /** 스택트레이스의 클래스 이름으로 소스 파일을 찾아 그 줄로 간다. 중첩·익명 클래스는 바깥 클래스 파일에 있다. */
    private static Target findLine(Project p, String type, int line) {
        int d = type.indexOf('$');
        String outer = d > 0 ? type.substring(0, d) : type;
        JavaPsiFacade jpf = JavaPsiFacade.getInstance(p);
        PsiClass cls = jpf.findClass(outer, GlobalSearchScope.projectScope(p));
        if (cls == null) cls = jpf.findClass(outer, GlobalSearchScope.allScope(p));
        if (cls == null) return null;
        var src = cls.getNavigationElement(); // 라이브러리면 첨부된 소스, 없으면 .class
        if (src.getContainingFile() == null) return null;
        VirtualFile file = src.getContainingFile().getVirtualFile();
        if (file == null || !"java".equals(file.getExtension())) return null;
        Document doc = FileDocumentManager.getInstance().getDocument(file);
        if (doc == null || doc.getLineCount() == 0) return null;
        int l = Math.min(Math.max(line, 1), doc.getLineCount()) - 1;
        int off = doc.getLineStartOffset(l);
        CharSequence cs = doc.getCharsSequence();
        while (off < doc.getLineEndOffset(l) && Character.isWhitespace(cs.charAt(off))) off++;
        return new Target(p, file, off, null);
    }
}
