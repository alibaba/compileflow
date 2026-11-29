/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import javax.lang.model.element.Modifier;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/** Analyze Java 17 declarations and references without resolving dependencies or executing processors. */
public final class JavaSourceAnalysis {
    private record Source(String key, String content, int index) {
        JavaFileObject file() {
            return new SimpleJavaFileObject(URI.create("string:///Source" + index + ".java"),
                    JavaFileObject.Kind.SOURCE) {
                @Override
                public String getName() {
                    return new String(Base64.getDecoder().decode(key), StandardCharsets.UTF_8);
                }

                @Override
                public CharSequence getCharContent(boolean ignored) {
                    return content;
                }
            };
        }
    }

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("Architecture checks require a JDK 17 or newer, not a JRE");
        }
        var sources = new ArrayList<Source>();
        var files = new ArrayList<JavaFileObject>();
        var decoder = Base64.getDecoder();
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = input.readLine()) != null;) {
                String[] fields = line.split("\t", -1);
                if (fields.length != 2) {
                    throw new IllegalArgumentException("Invalid source input");
                }
                Source source = new Source(fields[0],
                        new String(decoder.decode(fields[1]), StandardCharsets.UTF_8), sources.size());
                sources.add(source);
                files.add(source.file());
            }
        }
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var manager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                    List.of("--release", "17", "-proc:none"), null, files);
            var parsed = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(parsed::add);
            for (var diagnostic : diagnostics.getDiagnostics()) {
                if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                    throw new IllegalArgumentException("Java syntax error: " + diagnostic);
                }
            }
            Trees trees = Trees.instance(task);
            for (int index = 0; index < parsed.size(); index++) {
                CompilationUnitTree unit = parsed.get(index);
                String key = sources.get(index).key();
                String packageName = unit.getPackageName() == null ? "" : qualifiedName(unit.getPackageName());
                System.out.println(key + "\tP\t0\t" + packageName);
                for (Tree declaration : unit.getTypeDecls()) {
                    if (declaration instanceof ClassTree type
                            && type.getModifiers().getFlags().contains(Modifier.PUBLIC)) {
                        long offset = trees.getSourcePositions().getStartPosition(unit, type);
                        long line = unit.getLineMap().getLineNumber(offset);
                        System.out.println(key + "\tT\t" + line + "\t" + type.getSimpleName());
                    }
                }
                new TreePathScanner<Void, Void>() {
                    @Override
                    public Void visitCompilationUnit(CompilationUnitTree tree, Void ignored) {
                        // A package declaration declares ownership; it is not a dependency.
                        scan(tree.getPackageAnnotations(), ignored);
                        scan(tree.getImports(), ignored);
                        scan(tree.getTypeDecls(), ignored);
                        return null;
                    }

                    @Override
                    public Void visitMemberSelect(MemberSelectTree tree, Void ignored) {
                        String reference = qualifiedName(tree);
                        Tree parent = getCurrentPath().getParentPath().getLeaf();
                        boolean nestedQualifier = parent instanceof MemberSelectTree outer
                                && outer.getExpression() == tree;
                        if (reference != null && !nestedQualifier) {
                            long offset = trees.getSourcePositions().getStartPosition(unit, tree);
                            long line = unit.getLineMap().getLineNumber(offset);
                            System.out.println(key + "\tR\t" + line + "\t" + reference);
                        }
                        return super.visitMemberSelect(tree, ignored);
                    }
                }.scan(unit, null);
            }
        }
    }

    private static String qualifiedName(Tree tree) {
        if (tree instanceof IdentifierTree identifier) {
            return identifier.getName().toString();
        }
        if (tree instanceof MemberSelectTree select) {
            String owner = qualifiedName(select.getExpression());
            return owner == null ? null : owner + "." + select.getIdentifier();
        }
        return null;
    }
}
