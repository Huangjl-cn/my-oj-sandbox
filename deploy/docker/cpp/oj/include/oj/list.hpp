#pragma once
// 单链表：写成数组，例如 [1,2,3]；空链表是 []
#include "oj/io.hpp"

struct ListNode {
    int val;
    ListNode* next;
    ListNode() : val(0), next(nullptr) {}
    explicit ListNode(int x) : val(x), next(nullptr) {}
    ListNode(int x, ListNode* n) : val(x), next(n) {}
};

namespace oj {
template <> struct Codec<ListNode*> {
    static ListNode* from(const Value& v) {
        ListNode head;
        ListNode* tail = &head;
        for (std::size_t i = 0, n = v.size(); i < n; ++i) {
            tail->next = new ListNode(static_cast<int>(v[i].as_int()));
            tail = tail->next;
        }
        return head.next;
    }
    static void to(Out& out, ListNode* node) {
        out.begin_array();
        for (; node; node = node->next) out.integer(node->val);
        out.end_array();
    }
};
}  // namespace oj
