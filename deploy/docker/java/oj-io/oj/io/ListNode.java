package oj.io;

/**
 * 单链表节点，和 LeetCode 的写法一样。用例里写成数组，例如 [1,2,3]；空链表是 []。
 */
public class ListNode {

    public int val;

    public ListNode next;

    public ListNode() {
    }

    public ListNode(int val) {
        this.val = val;
    }

    public ListNode(int val, ListNode next) {
        this.val = val;
        this.next = next;
    }
}
