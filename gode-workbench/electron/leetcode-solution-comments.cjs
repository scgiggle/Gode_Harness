// 只读题解评论。讨论 ID 来自已打开的题解，回复 ID 来自已读到的主评论。
const COMMENT_FIELDS = `
  id numChildren pinned isEdited
  post {
    content voteUpCount creationDate status anonymous
    author { username profile { userSlug realName userAvatar } }
  }
`;
const COMMENTS_QUERY = `query workbenchSolutionComments($topicId: Int!, $orderBy: CommentOrderBy!, $skip: Int!) {
  commonTopicComments(topicId: $topicId, orderBy: $orderBy, skip: $skip, first: 10) {
    totalNum edges { node { ${COMMENT_FIELDS} } }
  }
}`;
const REPLIES_QUERY = `query workbenchSolutionCommentReplies($commentId: ID!, $skip: Int!) {
  commentReplyConnection(commentId: $commentId, skip: $skip, first: 5) {
    totalNum edges { node { ${COMMENT_FIELDS} } }
  }
}`;
const validSlug = value => typeof value === "string" && /^[a-zA-Z0-9_-]{1,240}$/.test(value);
const validId = value => typeof value === "string" && /^[1-9][0-9]{0,19}$/.test(value);
const nonnegative = value => Number.isSafeInteger(value) && value >= 0;
const text = (value, limit) => typeof value === "string" ? value.slice(0, limit) : "";
function commentOf(node) {
  if (!node || !validId(node.id) || !node.post || typeof node.post.status !== "string" ||
    (node.post.status === "Open" && typeof node.post.content !== "string"))
    throw new Error("力扣评论格式异常，请刷新重试");
  const post = node.post, hidden = post.status !== "Open";
  const anonymous = post.anonymous === true, author = anonymous || hidden ? null : post.author;
  return {
    id: node.id, content: hidden ? "这条评论暂不可见" : post.content,
    author: { name: anonymous ? "匿名用户" : hidden ? "力扣用户" : text(author?.profile?.realName, 300) || text(author?.username, 300) || "力扣用户",
      slug: text(author?.profile?.userSlug, 300), avatar: text(author?.profile?.userAvatar, 2000) },
    createdAt: nonnegative(post.creationDate) && post.creationDate <= 8640000000000
      ? new Date(post.creationDate * 1000).toISOString() : "",
    likes: nonnegative(post.voteUpCount) ? post.voteUpCount : 0,
    replyCount: nonnegative(node.numChildren) ? node.numChildren : 0,
    pinned: node.pinned === true, edited: node.isEdited === true, hidden,
  };
}
function pageOf(data, offset, limit) {
  if (!data || !nonnegative(data.totalNum) || !Array.isArray(data.edges) || data.edges.length > limit)
    throw new Error("力扣评论列表格式异常，请刷新重试");
  if (!data.edges.length && offset < data.totalNum)
    throw new Error("力扣未返回评论分页，请稍后重试");
  return { rows: data.edges.map(edge => commentOf(edge?.node)), total: data.totalNum,
    nextOffset: offset + data.edges.length, hasMore: offset + data.edges.length < data.totalNum };
}

function createSolutionComments({ graphql, identity, readArticle }) {
  const pending = new Map(), parents = new Map();
  function clear() { pending.clear(); parents.clear(); }
  async function request(action, { problemSlug, slug, offset = 0, order = "hot", commentId } = {}) {
    if (!validSlug(problemSlug) || !validSlug(slug) || !nonnegative(offset) || offset > 1000000 ||
      !["hot", "newest"].includes(order) || (action === "comment-replies" && !validId(commentId)))
      throw new Error("题解评论参数错误");
    const owner = identity(), articleKey = `${owner}:${problemSlug}:${slug}`;
    const article = readArticle(owner, problemSlug, slug);
    if (!article) throw new Error("请先从当前题目的题解列表打开题解，再查看评论");
    if (!Number.isInteger(article.topicId) || article.topicId <= 0 || article.topicId > 2147483647)
      throw new Error("力扣暂未提供此题解的评论，请在原文查看");
    const replies = action === "comment-replies";
    if (replies && !parents.has(`${articleKey}:${commentId}`))
      throw new Error("请先加载当前题解的评论，再展开回复");
    const key = `${articleKey}:${replies ? commentId : order}:${offset}`;
    if (pending.has(key)) return pending.get(key);
    const task = (async () => {
      const data = await graphql(replies ? REPLIES_QUERY : COMMENTS_QUERY,
        replies ? { commentId, skip: offset } : { topicId: article.topicId, orderBy: order === "newest" ? "NEW_TO_OLD" : "HOT", skip: offset },
        problemSlug, owner);
      if (identity() !== owner) throw new Error("力扣登录状态已变化，请重新打开题解");
      const page = pageOf(replies ? data.commentReplyConnection : data.commonTopicComments, offset, replies ? 5 : 10);
      if (!replies) for (const row of page.rows) {
        parents.set(`${articleKey}:${row.id}`, true);
        if (parents.size > 2000) parents.delete(parents.keys().next().value);
      }
      return { problemSlug, slug, order, ...(replies ? { commentId } : {}), ...page };
    })();
    pending.set(key, task);
    try { return await task; }
    finally { if (pending.get(key) === task) pending.delete(key); }
  }
  return { request, clear };
}
module.exports = { createSolutionComments };
