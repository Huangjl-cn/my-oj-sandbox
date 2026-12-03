"use strict";

/**
 * 判题读写库：链表、二叉树，和 LeetCode 的写法一样，可以和用例里的 JSON 数组互相转换。
 *
 *   const { TreeNode } = require("oj");
 *   const root = TreeNode.fromArray(JSON.parse(readLine()));   // [1,null,2,3] -> 树
 *   process.stdout.write(JSON.stringify(TreeNode.toArray(answer)));
 */

// 超过这么多个节点就当作有环（输出本来也写不下这么多）
const MAX_NODES = 1000000;

class ListNode {
  constructor(val = 0, next = null) {
    this.val = val;
    this.next = next;
  }

  /** [1,2,3] -> 链表的头；[] 或 null -> null */
  static fromArray(values) {
    const dummy = new ListNode();
    let tail = dummy;
    for (const value of values || []) {
      tail.next = new ListNode(value);
      tail = tail.next;
    }
    return dummy.next;
  }

  /** 链表 -> [1,2,3]；null -> [] */
  static toArray(head) {
    const values = [];
    for (let node = head; node; node = node.next) {
      if (values.length >= MAX_NODES) throw new Error("ListNode: the list has a cycle");
      values.push(node.val);
    }
    return values;
  }
}

class TreeNode {
  constructor(val = 0, left = null, right = null) {
    this.val = val;
    this.left = left;
    this.right = right;
  }

  /** 层序数组 -> 树的根；[] 或 null -> null */
  static fromArray(values) {
    if (!values || values.length === 0 || values[0] === null) return null;
    const root = new TreeNode(values[0]);
    const queue = [root];
    let head = 0;
    let i = 1;
    while (i < values.length && head < queue.length) {
      const node = queue[head++];
      if (i < values.length && values[i] !== null) {
        node.left = new TreeNode(values[i]);
        queue.push(node.left);
      }
      i++;
      if (i < values.length && values[i] !== null) {
        node.right = new TreeNode(values[i]);
        queue.push(node.right);
      }
      i++;
    }
    return root;
  }

  /** 树 -> 层序数组，末尾的 null 省略；null -> [] */
  static toArray(root) {
    const order = root ? [root] : [];
    let nodes = 0;
    for (let i = 0; i < order.length; i++) {
      const node = order[i];
      if (node) {
        if (++nodes > MAX_NODES) throw new Error("TreeNode: the tree has a cycle");
        order.push(node.left, node.right);
      }
    }
    while (order.length > 0 && !order[order.length - 1]) order.pop();
    return order.map((node) => (node ? node.val : null));
  }
}

module.exports = { ListNode, TreeNode };
