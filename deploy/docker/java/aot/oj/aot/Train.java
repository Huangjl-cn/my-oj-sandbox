package oj.aot;

import com.google.gson.Gson;
import oj.io.Json;
import oj.io.ListNode;
import oj.io.TreeNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;

/**
 * 构建镜像时生成 AOT 缓存用的训练程序：按初始代码模板的方式读写各种类型（包括链表、二叉树），再用一遍常用集合，
 * 让 JDK、Gson 和判题读写库里这些类提前加载、链接好。放在 oj.aot 包里，不会和用户代码里的类重名。
 */
public final class Train {

    private Train() {
    }

    public static void main(String[] args) throws IOException {
        Gson json = new Gson();
        Gson oj = Json.gson();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        StringBuilder out = new StringBuilder();
        String line;
        while ((line = in.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("L")) {
                ListNode head = oj.fromJson(line.substring(1), ListNode.class);
                ListNode reversed = null;
                for (ListNode node = head; node != null; ) {
                    ListNode next = node.next;
                    node.next = reversed;
                    reversed = node;
                    node = next;
                }
                out.append(oj.toJson(reversed, ListNode.class));
            } else if (line.startsWith("T")) {
                TreeNode root = oj.fromJson(line.substring(1), TreeNode.class);
                Deque<TreeNode> stack = new ArrayDeque<>();
                if (root != null) {
                    stack.push(root);
                }
                while (!stack.isEmpty()) {
                    TreeNode node = stack.pop();
                    TreeNode left = node.left;
                    node.left = node.right;
                    node.right = left;
                    if (node.left != null) {
                        stack.push(node.left);
                    }
                    if (node.right != null) {
                        stack.push(node.right);
                    }
                }
                out.append(oj.toJson(root, TreeNode.class)).append(oj.toJson(new int[]{1, 2}));
            } else if (line.startsWith("[[")) {
                int[][] matrix = json.fromJson(line, int[][].class);
                List<List<Integer>> rows = new ArrayList<>();
                for (int[] row : matrix) {
                    List<Integer> values = new ArrayList<>();
                    for (int value : row) {
                        values.add(value);
                    }
                    rows.add(values);
                }
                out.append(json.toJson(rows));
            } else if (line.startsWith("[\"")) {
                List<String> values = new ArrayList<>(Arrays.asList(json.fromJson(line, String[].class)));
                Collections.sort(values);
                out.append(json.toJson(values));
            } else if (line.startsWith("[")) {
                int[] array = json.fromJson(line, int[].class);
                Map<Integer, Integer> index = new HashMap<>();
                Set<Integer> seen = new HashSet<>();
                TreeMap<Integer, Integer> counts = new TreeMap<>();
                PriorityQueue<Integer> heap = new PriorityQueue<>();
                Deque<Integer> deque = new ArrayDeque<>();
                List<Integer> list = new ArrayList<>();
                for (int i = 0; i < array.length; i++) {
                    index.put(array[i], i);
                    seen.add(array[i]);
                    counts.merge(array[i], 1, Integer::sum);
                    heap.add(array[i]);
                    deque.addLast(array[i]);
                    list.add(array[i]);
                }
                int[] sorted = array.clone();
                Arrays.sort(sorted);
                Collections.sort(list);
                out.append(json.toJson(list)).append(json.toJson(sorted)).append(index.size()).append(seen.size())
                        .append(counts.size()).append(heap.peek()).append(deque.peekFirst());
            } else if (line.startsWith("\"")) {
                String value = json.fromJson(line, String.class);
                out.append(json.toJson(new StringBuilder(value).reverse().toString())).append(value.length());
            } else if ("true".equals(line) || "false".equals(line)) {
                out.append(json.toJson(Boolean.parseBoolean(line)));
            } else if (line.contains(".")) {
                out.append(json.toJson(Double.parseDouble(line)));
            } else {
                out.append(json.toJson(Long.parseLong(line))).append(json.toJson(Integer.parseInt("7")));
            }
            out.append('\n');
        }
        System.out.print(out);
    }
}
