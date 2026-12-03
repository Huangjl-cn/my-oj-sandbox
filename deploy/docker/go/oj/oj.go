// Package oj 是判题读写库：链表、二叉树，和 LeetCode 的写法一样，可以和用例里的 JSON 数组互相转换。
// 镜像里放在 Go 的标准库目录（$GOROOT/src/oj），没有 go.mod 也能 import "oj"。
//
//	type TreeNode = oj.TreeNode
//
//	var root *TreeNode
//	_ = oj.UnmarshalTree(readLine(in), &root)     // [1,null,2,3] -> 树
//	output, _ := oj.MarshalTree(answer)
package oj

import (
	"encoding/json"
	"errors"
)

// 超过这么多个节点就当作有环（输出本来也写不下这么多）
const maxNodes = 1000000

// ListNode 单链表节点。用例里写成数组，例如 [1,2,3]；空链表是 []
type ListNode struct {
	Val  int
	Next *ListNode
}

// TreeNode 二叉树节点。用例里按层序写成数组，空位写 null，例如 [1,null,2,3]；空树是 []
type TreeNode struct {
	Val   int
	Left  *TreeNode
	Right *TreeNode
}

// UnmarshalList 把 [1,2,3] 读成链表；[] 或 null 是 nil
func UnmarshalList(data []byte, head **ListNode) error {
	var values []int
	if err := json.Unmarshal(data, &values); err != nil {
		return err
	}
	dummy := &ListNode{}
	tail := dummy
	for _, value := range values {
		tail.Next = &ListNode{Val: value}
		tail = tail.Next
	}
	*head = dummy.Next
	return nil
}

// MarshalList 把链表写成 [1,2,3]；nil 是 []。链表有环时 panic
func MarshalList(head *ListNode) ([]byte, error) {
	values := []int{}
	for node := head; node != nil; node = node.Next {
		if len(values) >= maxNodes {
			panic(errors.New("ListNode: the list has a cycle"))
		}
		values = append(values, node.Val)
	}
	return json.Marshal(values)
}

// UnmarshalTree 把层序数组 [1,null,2,3] 读成树；[] 或 null 是 nil
func UnmarshalTree(data []byte, root **TreeNode) error {
	var values []*int
	if err := json.Unmarshal(data, &values); err != nil {
		return err
	}
	*root = nil
	if len(values) == 0 || values[0] == nil {
		return nil
	}
	*root = &TreeNode{Val: *values[0]}
	queue := []*TreeNode{*root}
	for head, i := 0, 1; i < len(values) && head < len(queue); head++ {
		node := queue[head]
		for _, child := range []**TreeNode{&node.Left, &node.Right} {
			if i < len(values) && values[i] != nil {
				*child = &TreeNode{Val: *values[i]}
				queue = append(queue, *child)
			}
			i++
		}
	}
	return nil
}

// MarshalTree 把树写成层序数组，空位写 null，末尾的 null 省略；nil 是 []。树里有环时 panic
func MarshalTree(root *TreeNode) ([]byte, error) {
	order := []*TreeNode{}
	if root != nil {
		order = append(order, root)
	}
	nodes := 0
	for i := 0; i < len(order); i++ {
		if node := order[i]; node != nil {
			nodes++
			if nodes > maxNodes {
				panic(errors.New("TreeNode: the tree has a cycle"))
			}
			order = append(order, node.Left, node.Right)
		}
	}
	for len(order) > 0 && order[len(order)-1] == nil {
		order = order[:len(order)-1]
	}
	values := make([]*int, len(order))
	for i, node := range order {
		if node != nil {
			value := node.Val
			values[i] = &value
		}
	}
	return json.Marshal(values)
}
