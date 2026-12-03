"""判题读写库：链表、二叉树，和 LeetCode 的写法一样，可以和用例里的 JSON 数组互相转换。

    import json
    from oj import TreeNode

    root = TreeNode.from_list(json.loads(input()))      # [1,null,2,3] -> 树
    print(json.dumps(TreeNode.to_list(answer), separators=(",", ":")), end="")
"""

__all__ = ["ListNode", "TreeNode"]

# 超过这么多个节点就当作有环（输出本来也写不下这么多）
MAX_NODES = 1_000_000


class ListNode:
    """单链表节点。用例里写成数组，例如 [1,2,3]；空链表是 []"""

    def __init__(self, val=0, next=None):
        self.val = val
        self.next = next

    def __repr__(self):
        return f"ListNode({ListNode.to_list(self)})"

    @staticmethod
    def from_list(values):
        """[1,2,3] -> 链表的头；[] 或 None -> None"""
        dummy = tail = ListNode()
        for value in values or []:
            tail.next = ListNode(value)
            tail = tail.next
        return dummy.next

    @staticmethod
    def to_list(head):
        """链表 -> [1,2,3]；None -> []"""
        values = []
        while head is not None:
            if len(values) >= MAX_NODES:
                raise ValueError("ListNode: the list has a cycle")
            values.append(head.val)
            head = head.next
        return values


class TreeNode:
    """二叉树节点。用例里按层序写成数组，空位写 null，例如 [1,null,2,3]；空树是 []"""

    def __init__(self, val=0, left=None, right=None):
        self.val = val
        self.left = left
        self.right = right

    def __repr__(self):
        return f"TreeNode({TreeNode.to_list(self)})"

    @staticmethod
    def from_list(values):
        """层序数组 -> 树的根；[] 或 None -> None"""
        if not values or values[0] is None:
            return None
        root = TreeNode(values[0])
        queue = [root]
        head = 0
        i = 1
        while i < len(values) and head < len(queue):
            node = queue[head]
            head += 1
            if i < len(values) and values[i] is not None:
                node.left = TreeNode(values[i])
                queue.append(node.left)
            i += 1
            if i < len(values) and values[i] is not None:
                node.right = TreeNode(values[i])
                queue.append(node.right)
            i += 1
        return root

    @staticmethod
    def to_list(root):
        """树 -> 层序数组，末尾的 None 省略；None -> []"""
        order = [root] if root is not None else []
        nodes = 0
        i = 0
        while i < len(order):
            node = order[i]
            i += 1
            if node is not None:
                nodes += 1
                if nodes > MAX_NODES:
                    raise ValueError("TreeNode: the tree has a cycle")
                order.append(node.left)
                order.append(node.right)
        while order and order[-1] is None:
            order.pop()
        return [None if node is None else node.val for node in order]
