#pragma once
// 二叉树：和 LeetCode 一样按层序写成数组，空位写 null，末尾的 null 省略，例如 [1,null,2,3]
#include <stdexcept>
#include <vector>

#include "oj/io.hpp"

struct TreeNode {
    int val;
    TreeNode* left;
    TreeNode* right;
    TreeNode() : val(0), left(nullptr), right(nullptr) {}
    explicit TreeNode(int x) : val(x), left(nullptr), right(nullptr) {}
    TreeNode(int x, TreeNode* l, TreeNode* r) : val(x), left(l), right(r) {}
};

namespace oj {
template <> struct Codec<TreeNode*> {
    // 超过这么多个节点就当作有环（左右孩子指回了祖先）
    static constexpr std::size_t MAX_NODES = 1000000;

    static TreeNode* from(const Value& v) {
        std::size_t n = v.size();
        if (n == 0 || v[0].is_null()) return nullptr;
        std::vector<TreeNode*> queue{new TreeNode(static_cast<int>(v[0].as_int()))};
        std::size_t head = 0;
        std::size_t i = 1;
        while (i < n && head < queue.size()) {
            TreeNode* node = queue[head++];
            for (TreeNode** child : {&node->left, &node->right}) {
                if (i < n && !v[i].is_null()) {
                    *child = new TreeNode(static_cast<int>(v[i].as_int()));
                    queue.push_back(*child);
                }
                ++i;
            }
        }
        return queue[0];
    }
    static void to(Out& out, TreeNode* root) {
        std::vector<TreeNode*> order;
        if (root) order.push_back(root);
        for (std::size_t i = 0, nodes = 0; i < order.size(); ++i) {
            if (order[i]) {
                if (++nodes > MAX_NODES) throw std::runtime_error("TreeNode: the tree has a cycle");
                order.push_back(order[i]->left);
                order.push_back(order[i]->right);
            }
        }
        while (!order.empty() && order.back() == nullptr) order.pop_back();
        out.begin_array();
        for (TreeNode* node : order) {
            if (node) {
                out.integer(node->val);
            } else {
                out.null();
            }
        }
        out.end_array();
    }
};
}  // namespace oj
