package oj.io;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 判题用的 Gson：和 new Gson() 一样，另外认得链表（ListNode）和二叉树（TreeNode）。
 *
 * <pre>
 * Gson json = Json.gson();
 * TreeNode root = json.fromJson(line, TreeNode.class);
 * System.out.print(json.toJson(answer, TreeNode.class));   // 答案是 null 时打印 []
 * </pre>
 */
public final class Json {

    /**
     * 超过这么多个节点就当作有环（输出本来也写不下这么多）
     */
    static final int MAX_NODES = 1_000_000;

    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(ListNode.class, new ListNodeAdapter())
            .registerTypeAdapter(TreeNode.class, new TreeNodeAdapter())
            .create();

    private Json() {
    }

    public static Gson gson() {
        return GSON;
    }

    /**
     * 链表 ⇄ [1,2,3]
     */
    static final class ListNodeAdapter extends TypeAdapter<ListNode> {

        @Override
        public void write(JsonWriter out, ListNode head) throws IOException {
            out.beginArray();
            int count = 0;
            for (ListNode node = head; node != null; node = node.next) {
                if (++count > MAX_NODES) {
                    throw new IllegalStateException("ListNode: the list has a cycle");
                }
                out.value(node.val);
            }
            out.endArray();
        }

        @Override
        public ListNode read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            ListNode dummy = new ListNode();
            ListNode tail = dummy;
            in.beginArray();
            while (in.hasNext()) {
                tail.next = new ListNode(in.nextInt());
                tail = tail.next;
            }
            in.endArray();
            return dummy.next;
        }
    }

    /**
     * 二叉树 ⇄ 层序数组 [1,null,2,3]，末尾的 null 省略
     */
    static final class TreeNodeAdapter extends TypeAdapter<TreeNode> {

        @Override
        public void write(JsonWriter out, TreeNode root) throws IOException {
            List<TreeNode> order = new ArrayList<>();
            if (root != null) {
                order.add(root);
            }
            int nodes = 0;
            for (int i = 0; i < order.size(); i++) {
                TreeNode node = order.get(i);
                if (node != null) {
                    if (++nodes > MAX_NODES) {
                        throw new IllegalStateException("TreeNode: the tree has a cycle");
                    }
                    order.add(node.left);
                    order.add(node.right);
                }
            }
            int size = order.size();
            while (size > 0 && order.get(size - 1) == null) {
                size--;
            }
            out.beginArray();
            for (int i = 0; i < size; i++) {
                TreeNode node = order.get(i);
                if (node == null) {
                    out.nullValue();
                } else {
                    out.value(node.val);
                }
            }
            out.endArray();
        }

        @Override
        public TreeNode read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            List<Integer> values = new ArrayList<>();
            in.beginArray();
            while (in.hasNext()) {
                if (in.peek() == JsonToken.NULL) {
                    in.nextNull();
                    values.add(null);
                } else {
                    values.add(in.nextInt());
                }
            }
            in.endArray();
            if (values.isEmpty() || values.get(0) == null) {
                return null;
            }
            List<TreeNode> queue = new ArrayList<>();
            TreeNode root = new TreeNode(values.get(0));
            queue.add(root);
            int head = 0;
            int i = 1;
            while (i < values.size() && head < queue.size()) {
                TreeNode node = queue.get(head++);
                if (i < values.size() && values.get(i) != null) {
                    node.left = new TreeNode(values.get(i));
                    queue.add(node.left);
                }
                i++;
                if (i < values.size() && values.get(i) != null) {
                    node.right = new TreeNode(values.get(i));
                    queue.add(node.right);
                }
                i++;
            }
            return root;
        }
    }
}
