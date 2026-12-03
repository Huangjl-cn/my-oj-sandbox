package oj.io;

/**
 * 二叉树节点，和 LeetCode 的写法一样。用例里按层序写成数组，空位写 null，例如 [1,null,2,3]；空树是 []。
 */
public class TreeNode {

    public int val;

    public TreeNode left;

    public TreeNode right;

    public TreeNode() {
    }

    public TreeNode(int val) {
        this.val = val;
    }

    public TreeNode(int val, TreeNode left, TreeNode right) {
        this.val = val;
        this.left = left;
        this.right = right;
    }
}
