package com.md.agentplatform.server.tool.git;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.util.JsonUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 计算本地 API 快照相对于物化基线的改动，并转换为 GitLab Commits API 的 actions。
 *
 * <p>工作区没有 .git/index，因此这里直接按文件内容比较文件树。Git 不跟踪空目录，
 * 所以空目录不产生 action。工作区清单和任意层级的 .git 目录属于本地运行数据，
 * 不参与推送。
 */
final class GitlabPushPlan {

    static final String CREATE = "create";
    static final String UPDATE = "update";
    static final String DELETE = "delete";

    private GitlabPushPlan() {
    }

    record Change(String action, String path, Path contentFile) {
    }

    /**
     * 比较基线目录与本地工作区。删除动作排在新增/修改之前，避免文件与目录互换时
     * 出现路径占用的顺序问题。
     */
    static List<Change> diff(Path baseRoot, Path workspaceRoot) throws IOException {
        Map<String, Path> baseFiles = filesByRelativePath(baseRoot);
        Map<String, Path> localFiles = filesByRelativePath(workspaceRoot);

        TreeSet<String> paths = new TreeSet<>();
        paths.addAll(baseFiles.keySet());
        paths.addAll(localFiles.keySet());

        List<Change> deletions = new ArrayList<>();
        List<Change> upserts = new ArrayList<>();
        for (String path : paths) {
            Path oldFile = baseFiles.get(path);
            Path newFile = localFiles.get(path);
            if (oldFile != null && newFile == null) {
                deletions.add(new Change(DELETE, path, null));
            } else if (oldFile == null) {
                upserts.add(new Change(CREATE, path, newFile));
            } else if (Files.mismatch(oldFile, newFile) != -1L) {
                upserts.add(new Change(UPDATE, path, newFile));
            }
        }
        deletions.sort(Comparator.comparing(Change::path));
        upserts.sort(Comparator.comparing(Change::path));

        List<Change> result = new ArrayList<>(deletions.size() + upserts.size());
        result.addAll(deletions);
        result.addAll(upserts);
        return result;
    }

    /** 生成 POST /projects/:id/repository/commits 的 JSON 请求体。 */
    static ObjectNode payload(String branch, String message, List<Change> changes) throws IOException {
        ObjectNode payload = JsonUtil.newObject();
        payload.put("branch", branch);
        payload.put("commit_message", message);
        ArrayNode actions = payload.putArray("actions");

        for (Change change : changes) {
            ObjectNode action = actions.addObject();
            action.put("action", change.action());
            action.put("file_path", change.path());
            if (DELETE.equals(change.action())) {
                continue;
            }

            byte[] content = Files.readAllBytes(change.contentFile());
            String text = utf8Text(content);
            if (text != null) {
                action.put("content", text);
            } else {
                // 二进制内容不能当文本解码；Base64 可保证 Git 中保存的字节完全一致。
                action.put("content", Base64.getEncoder().encodeToString(content));
                action.put("encoding", "base64");
            }
        }
        return payload;
    }

    private static Map<String, Path> filesByRelativePath(Path root) throws IOException {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Map<String, Path> files = new TreeMap<>();
        try (var stream = Files.walk(normalizedRoot)) {
            for (Path file : stream.filter(path -> !ignored(normalizedRoot, path)).toList()) {
                BasicFileAttributes attributes = Files.readAttributes(
                        file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attributes.isDirectory()) {
                    continue;
                }
                if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
                    throw new IllegalArgumentException(
                            "工作区只支持普通文件，不能推送符号链接或特殊文件: "
                                    + relative(normalizedRoot, file));
                }
                files.put(relative(normalizedRoot, file), file);
            }
        }
        return files;
    }

    private static boolean ignored(Path root, Path path) {
        if (root.equals(path)) {
            return false;
        }
        Path relative = root.relativize(path);
        if (relative.getNameCount() == 1
                && GitlabWorkspaceManager.MANIFEST_FILE.equals(relative.getFileName().toString())) {
            return true;
        }
        for (Path part : relative) {
            if (".git".equals(part.getFileName().toString())) {
                return true;
            }
        }
        return false;
    }

    private static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    /**
     * 合法且不含 NUL 的 UTF-8 按文本提交，保留原始换行和 BOM；其余按二进制处理。
     */
    private static String utf8Text(byte[] content) {
        for (byte value : content) {
            if (value == 0) {
                return null;
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
