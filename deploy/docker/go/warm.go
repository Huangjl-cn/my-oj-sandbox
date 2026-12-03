// 部署时用它预热 Go 的编译缓存（oj-gocache 卷）：把做题常用的标准库包和判题读写库 oj 先编译一遍，
// 缓存丢了以后的第一次提交就不用从头编译标准库（实测要 19 秒、218MB）。见 prepare-sandbox-images.sh
package main

import (
	"bufio"
	"container/heap"
	"container/list"
	"encoding/json"
	"fmt"
	"maps"
	"math"
	"math/bits"
	"oj"
	"os"
	"slices"
	"sort"
	"strconv"
	"strings"
	"unicode"
)

type intHeap []int

func (h intHeap) Len() int           { return len(h) }
func (h intHeap) Less(i, j int) bool { return h[i] < h[j] }
func (h intHeap) Swap(i, j int)      { h[i], h[j] = h[j], h[i] }
func (h *intHeap) Push(x any)        { *h = append(*h, x.(int)) }
func (h *intHeap) Pop() any {
	old := *h
	x := old[len(old)-1]
	*h = old[:len(old)-1]
	return x
}

func main() {
	in := bufio.NewReader(os.Stdin)
	out := bufio.NewWriter(os.Stdout)
	defer out.Flush()
	line, _ := in.ReadString('\n')
	var nums []int
	_ = json.Unmarshal([]byte(line), &nums)
	h := &intHeap{}
	heap.Init(h)
	queue := list.New()
	for _, n := range nums {
		heap.Push(h, n)
		queue.PushBack(n)
	}
	slices.Sort(nums)
	sort.Ints(nums)
	keys := slices.Collect(maps.Keys(map[string]int{"a": 1}))
	encoded, _ := json.Marshal(nums)
	var root *oj.TreeNode
	_ = oj.UnmarshalTree([]byte("[1,null,2]"), &root)
	tree, _ := oj.MarshalTree(root)
	var head *oj.ListNode
	_ = oj.UnmarshalList([]byte("[1,2]"), &head)
	list, _ := oj.MarshalList(head)
	fmt.Fprint(out, string(encoded), string(tree), string(list), len(keys), math.MaxInt64 > 0, bits.OnesCount(7),
		strconv.Itoa(queue.Len()), strings.TrimSpace(" x "), unicode.IsDigit('1'))
}
