package com.sce.engine;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Works out the package and the class to run from the submitted source. */
public record SourceInfo(String packageName, String className) {

    private static final Pattern NOISE = Pattern.compile(
            "//[^\\n]*+|/\\*(?:[^*]++|\\*(?!/))*+\\*/|\"\"\"(?:[^\"]++|\"(?!\"\"))*+\"\"\"" +
            "|\"(?:[^\"\\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\n]++|\\\\.)*+'");
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w$.]+)\\s*;");
    private static final Pattern PUBLIC_TYPE = Pattern.compile(
            "\\bpublic\\s+(?:(?:final|abstract|sealed|non-sealed|strictfp)\\s+)*(?:class|record|enum|interface)\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern ANY_TYPE = Pattern.compile("\\b(?:class|record|enum|interface)\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern MAIN = Pattern.compile("\\bstatic\\s+(?:final\\s+)?void\\s+main\\s*\\(|\\bvoid\\s+main\\s*\\(");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][\\w$]{0,99}");

    public String qualifiedName() {
        return packageName.isEmpty() ? className : packageName + "." + className;
    }

    public static boolean isIdentifier(String name) {
        return name != null && IDENTIFIER.matcher(name).matches();
    }

    public static SourceInfo from(String source, String requestedName) {
        String code = NOISE.matcher(source).replaceAll(" ");
        Matcher pkg = PACKAGE.matcher(code);
        String packageName = pkg.find() ? pkg.group(1) : "";

        Matcher publicType = PUBLIC_TYPE.matcher(code);
        if (publicType.find()) {
            return new SourceInfo(packageName, publicType.group(1));
        }
        Matcher main = MAIN.matcher(code);
        if (main.find()) {
            Matcher type = ANY_TYPE.matcher(code.substring(0, main.start()));
            String owner = null;
            while (type.find()) {
                owner = type.group(1);
            }
            if (owner != null) {
                return new SourceInfo(packageName, owner);
            }
        }
        return new SourceInfo(packageName, requestedName);
    }
}
