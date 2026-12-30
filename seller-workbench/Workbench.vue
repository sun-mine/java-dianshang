<script setup>
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { md5 } from './utils/md5'
const nav = [
  '订单服务',
  '商品承诺',
  '知识资料',
  '导入任务',
  '客服助手',
  '待办与审计',
  '历史查询',
  '运营配置',
  '交易沙箱',
]
const state = ref(null),
  user = ref('kb1owner'),
  pass = ref(''),
  msg = ref(''),
  page = ref(0),
  busy = ref(false)
const filter = ref(new URLSearchParams(location.search).get('order') || ''),
  answer = ref(null),
  results = ref([]),
  file = ref(null)
const selected = ref(null),
  advice = ref(null),
  graph = ref(null),
  historyRows = ref([]),
  rule = ref(null),
  doc = ref(null)
const sku = ref(''),
  item = ref(''),
  question = ref('可以放进洗碗机吗？'),
  mode = ref('hybrid')
const role = computed(() => state.value?.me.role),
  owner = computed(() => role.value === 'owner'),
  edit = computed(() => role.value !== 'agent')
const roles = { owner: '店长', editor: '运营', agent: '客服' }
const labels = {
  DRAFT: '待审核',
  INDEXING: '建索引中',
  LIVE: '已发布',
  WITHDRAWN: '已撤回',
  DONE: '已完成',
  READY: '待处理',
  RUNNING: '执行中',
  QUEUED: '队列中',
  FAILED: '失败',
  PENDING: '待发货',
  CANCELLED: '已取消',
  SENT: '已寄出',
  FREE: '可免费补寄',
  PAID: '付费补寄',
  EXHAUSTED: '额度已用完',
  MANUAL: '转人工',
}
let timer,
  epoch = 0,
  poll,
  requestId = ''
function downloadText(name, text, type = 'text/plain') {
  const url = URL.createObjectURL(new Blob([text], { type }))
  const link = document.createElement('a')
  link.href = url
  link.download = name
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
function tip(t) {
  msg.value = t
  clearTimeout(timer)
  timer = setTimeout(() => (msg.value = ''), 4200)
}
function logout() {
  epoch++
  lab.value = null
  lookup.value = ''
  ops.value = historyPage.value = scopeCheck.value = null
  historyQuery.value = ''
  resetJobs()
  source.value = null
  localStorage.removeItem('accessToken')
  state.value = null
  answer.value = advice.value = graph.value = selected.value = rule.value = doc.value = null
  historyRows.value = []
  file.value = null
  sku.value = item.value = filter.value = question.value = ''
  results.value = []
  page.value = 0
}
async function api(path, body, login = false) {
  const token = localStorage.getItem('accessToken')
  const headers = login ? { uuid: crypto.randomUUID() } : { accessToken: token }
  let data = body
  if (body && !(body instanceof FormData || body instanceof URLSearchParams)) {
    headers['Content-Type'] = 'application/json'
    data = JSON.stringify(body)
  }
  const res = await fetch(login ? '/store/passport/login/userLogin' : '/store/knowledge/' + path, {
    method: body ? 'POST' : 'GET',
    headers,
    body: data,
  })
  const json = await res.json()
  if (!login && token !== localStorage.getItem('accessToken')) throw Error('账号已切换，请刷新')
  if (json.code === 401) logout()
  if (!json.success) throw Error(json.message || '操作失败，请重试')
  return json.result
}
const lab = ref(null),
  labSku = ref('8800100'),
  lookup = ref('')
const events = {
  PAY: '确认付款',
  SHIP: '模拟发货',
  DELIVER: '确认签收',
  REFUND: '全额退款',
}
const transitions = {
  UNPAID: ['PAY'],
  PAID: ['SHIP', 'REFUND'],
  SHIPPED: ['DELIVER'],
  DELIVERED: ['REFUND'],
  REFUNDED: [],
}
const progress = {
  UNPAID: '待付款',
  PAID: '待发货',
  SHIPPED: '运输中',
  DELIVERED: '已签收',
  REFUNDED: '已退款',
}
async function inspectLab(item) {
  if (!/^SB[0-9a-f]{16}$/.test(item)) throw Error('请填写沙箱订单行号')
  lab.value = await api('sandbox/orders/' + item)
  lookup.value = item
}
async function createLab() {
  const row = await api('sandbox/orders?sku=' + encodeURIComponent(labSku.value), {})
  await inspectLab(row.item_sn)
}
async function sendEvent(kind) {
  const row = lab.value.order
  const money = ['PAY', 'REFUND'].includes(kind)
  await api('sandbox/orders/' + row.item_sn + '/events', {
    eventId: row.item_sn + '-' + kind,
    kind,
    tracking: money ? '' : 'LOCAL-' + row.item_sn.toUpperCase(),
    amountFen: money ? row.amount_fen : 0,
  })
  await inspectLab(row.item_sn)
}
async function downloadOriginal(job) {
  const token = localStorage.getItem('accessToken')
  const res = await fetch('/store/knowledge/jobs/' + job.id + '/original', {
    headers: { accessToken: token },
  })
  if (!res.ok || !res.headers.get('Content-Type')?.includes('application/octet-stream'))
    throw Error('原件不可用或无权限')
  const content = await res.blob()
  if (token === localStorage.getItem('accessToken'))
    downloadText('source-' + job.id + '.' + job.kind.toLowerCase(), content, 'application/octet-stream')
}
async function refresh() {
  const n = ++epoch
  const x = await api('overview?filter=' + encodeURIComponent(filter.value))
  if (n !== epoch) return
  if (!state.value || state.value.me.store !== x.me.store) {
    labSku.value = x.me.store === '88002' ? '8800200' : '8800100'
    lab.value = null
    lookup.value = ''
  }
  state.value = x
  if (page.value === 8 && owner.value && lab.value) await inspectLab(lab.value.order.item_sn)
  if (page.value === 7 && owner.value) await fetchOps()
  if (page.value === 6) await fetchHistory()
  if (page.value === 3) await loadJobs()
  if (!sku.value) sku.value = x.products[0]?.sku || x.items[0]?.sku_id || ''
}
async function run(fn, success = '') {
  if (busy.value) return
  busy.value = true
  try {
    await fn()
    if (success) tip(success)
  } catch (e) {
    tip(e.message)
  } finally {
    busy.value = false
  }
}
async function login() {
  const auth = await api(
    '',
    new URLSearchParams({ username: user.value, password: md5(pass.value) }),
    true,
  )
  localStorage.setItem('accessToken', auth.accessToken)
  pass.value = ''
  await refresh()
}
function action(path, body = {}, done = () => {}) {
  return run(async () => {
    const r = await api(path, body)
    done(r)
    await refresh()
  }, '已提交')
}
async function detail(x) {
  selected.value = x
  advice.value = graph.value = null
  requestId = crypto.randomUUID()
  advice.value = await api('items/' + encodeURIComponent(x.sn) + '/lid-replacement')
  graph.value = await api('graph/' + encodeURIComponent(x.sn))
}
function ask(x) {
  page.value = 4
  sku.value = x.sku_id
  item.value = x.sn
  question.value = '这单还能免费补寄杯盖吗？'
  answer.value = null
  results.value = []
}
function closeDocument() {
  doc.value = null
  historyRows.value = []
}
function newDoc(x) {
  scopeCheck.value = null
  doc.value = { sku: sku.value, scope: 'SKU', title: '', body: '', visibility: 'PUBLIC', expected: 0 }
  if (x) {
    Object.assign(doc.value, {
      sku: x.scope === 'SKU' ? x.sku : '',
      docId: x.id,
      original: x.sku,
      scope: x.scope,
      title: x.title,
      body: x.body,
      visibility: x.visibility,
      expected: x.version,
    })
  }
}
const jobPage = ref(null),
  batch = ref(0),
  failedOnly = ref(false),
  cursors = ref([0]),
  source = ref(null)
let jobEpoch = 0
function resetJobs(id = 0, failed = false) {
  jobEpoch++
  batch.value = id
  failedOnly.value = failed
  cursors.value = [0]
  jobPage.value = null
}
async function loadJobs() {
  const n = ++jobEpoch
  const data = await api(
    'jobs?' +
      new URLSearchParams({ before: cursors.value.at(-1), batch: batch.value, failed: failedOnly.value }),
  )
  if (n === jobEpoch) jobPage.value = data
}
function showJobs(id = 0, failed = false) {
  resetJobs(id, failed)
  return run(loadJobs)
}
async function turnJobs(forward) {
  const old = cursors.value
  cursors.value = forward ? [...old, jobPage.value.next] : old.slice(0, -1)
  try {
    await loadJobs()
  } catch (e) {
    cursors.value = old
    throw e
  }
}
async function exportErrors() {
  const rows = []
  let before = 0
  const id = batch.value
  do {
    const data = await api('jobs?' + new URLSearchParams({ before, batch: id, failed: true, size: 100 }))
    // Do not export spreadsheet contents or user-supplied titles.
    for (const { id, batch_id, sheet_row, kind, error } of data.rows)
      rows.push({ id, batch_id, sheet_row, kind, error })
    before = data.next
  } while (before)
  if (!rows.length) return tip('没有失败记录')
  downloadText(
    (id ? '批次-' + id + '-' : '') + '导入失败明细.json',
    JSON.stringify(rows, null, 2),
    'application/json',
  )
}
async function inspectCitation(c) {
  const rows = await api('documents/' + c.doc + '/history')
  const revision = rows.find((x) => x.rev === c.revision)
  if (!revision || revision.status !== 'LIVE') throw Error('引用版本已失效，请重新查询')
  if (revision.body.slice(c.start, c.end) !== c.content) throw Error('引用位置不一致，请人工核对')
  source.value = { ...c, body: revision.body }
  await nextTick()
  document.querySelector('.drawer mark')?.scrollIntoView({ block: 'center' })
}
function uploadFile() {
  const data = new FormData()
  const excel = file.value.name.toLowerCase().endsWith('.xlsx')
  data.append('file', file.value)
  return action('imports?sku=' + encodeURIComponent(sku.value), data, (id) => resetJobs(excel ? id : 0))
}
const ops = ref(null),
  historyPage = ref(null),
  historyArea = ref('orders'),
  historyQuery = ref(''),
  historyStack = ref(['0']),
  scopeCheck = ref(null)
const sections = {
  orders: '订单',
  products: '商品',
  docs: '资料',
  applications: '补寄',
  feedback: '待办',
  events: '审计',
}
const configFields = [
  ['upload', '文件上传次数 / 分钟', 60],
  ['search', '店内搜索次数 / 分钟', 600],
  ['assist', '客服咨询次数 / 分钟', 60],
  ['attempts', '单个资料任务最多执行次数', 5],
]
async function fetchHistory(step = 0) {
  const stack =
    step === 0
      ? ['0']
      : step > 0
        ? [...historyStack.value, historyPage.value.next]
        : historyStack.value.slice(0, -1)
  const area = historyArea.value
  const query = new URLSearchParams({ before: stack.at(-1), q: historyQuery.value })
  const result = await api('history/' + area + '?' + query)
  if (area === historyArea.value) {
    historyPage.value = result
    historyStack.value = stack
  }
}
async function fetchOps() {
  const result = await api('operations')
  result.staff.forEach((s) => (s.next = s.role))
  ops.value = result
}
async function showScope() {
  const d = doc.value
  if (!d || d.scope === 'STORE') return
  const sku = d.sku
  const result = await api('target/' + encodeURIComponent(sku))
  if (doc.value !== d || d.sku !== sku) return
  if (!result[d.scope.toLowerCase()]) throw Error('商品缺少此范围的关联信息')
  if (d.expected && String(d.original) !== String(result[d.scope.toLowerCase()]))
    throw Error('该规格与原资料范围不一致')
  scopeCheck.value = { ...result, scope: d.scope }
}
const validScope = computed(
  () =>
    doc.value?.scope === 'STORE' ||
    (scopeCheck.value?.scope === doc.value?.scope &&
      String(scopeCheck.value?.sku) === String(doc.value?.sku)),
)
function activate(i) {
  if (busy.value) return
  if (i === 7) run(fetchOps)
  if (i === 6) run(() => fetchHistory())
  if (i < 2 && i !== page.value && filter.value) {
    filter.value = ''
    refresh().catch((e) => tip(e.message))
  }
  page.value = i
  source.value = null
  if (i === 3) loadJobs().catch((e) => tip(e.message))
  selected.value = rule.value = doc.value = null
  historyRows.value = []
  results.value = []
  answer.value = null
}
onMounted(() => {
  if (localStorage.getItem('accessToken')) run(refresh)
  poll = setInterval(() => {
    if (state.value && !busy.value && [2, 3].includes(page.value))
      (page.value === 3 ? loadJobs() : refresh()).catch((e) => tip(e.message))
  }, 4500)
})
onUnmounted(() => {
  clearInterval(poll)
  clearTimeout(timer)
})
</script>
<template>
  <div class="toast" v-if="msg" role="alert">{{ msg }}</div>
  <main v-if="!state" class="gate">
    <form @submit.prevent="run(login)" class="login">
      <strong><i>山</i> 山岚 · 商家工作台</strong>
      <h1>登录店铺</h1>
      <p>使用 Lilishop 商家账号管理商品知识与售后承诺</p>
      <label>账号<input autocomplete="username" v-model="user" required /></label>
      <label>密码<input autocomplete="current-password" type="password" v-model="pass" required /></label>
      <button class="primary" :disabled="busy">{{ busy ? '登录中…' : '登录工作台' }}</button>
    </form>
  </main>
  <div v-else class="layout" :aria-busy="busy">
    <aside>
      <strong><i>山</i> 商家工作台</strong><small>店铺运营</small>
      <button
        v-for="(t, i) in nav"
        v-show="i < 7 || owner"
        :key="t"
        :class="{ active: page === i }"
        @click="activate(i)"
      >
        <span>0{{ i + 1 }}</span
        >{{ t }}
      </button>
      <div class="profile">
        <b>{{ state.me.name }}</b>
        <p>{{ roles[role] }} · {{ state.me.store }}</p>
        <button @click="logout">退出登录</button>
      </div>
    </aside>
    <main>
      <header>
        <div>
          <small>{{ state.me.name }}　/　{{ roles[role] }}</small>
          <h1>{{ nav[page] }}</h1>
        </div>
        <form class="bar" @submit.prevent="run(refresh)">
          <input v-if="page < 2" placeholder="搜索单号、商品名或 SKU" v-model="filter" /><button>
            {{ busy ? '处理中…' : page < 2 ? '查询' : '刷新' }}
          </button>
        </form>
      </header>
      <section v-if="page === 0">
        <div class="metrics">
          <article>
            订单行 <b>{{ state.items.length }}</b>
          </article>
          <article>
            已绑定承诺 <b>{{ state.items.filter((i) => i.revision).length }}</b>
          </article>
          <article>
            待处理补寄 <b>{{ state.applications.filter((i) => i.state === 'PENDING').length }}</b>
          </article>
        </div>
        <div class="panel">
          <h3>订单明细 <small>最近 60 行</small></h3>
          <table>
            <thead>
              <tr>
                <th>商品 / 订单行</th>
                <th>订单号</th>
                <th>承诺版本</th>
                <th>已用 / 上限</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="x in state.items" :key="x.sn">
                <td>
                  <b>{{ x.goods_name }}</b
                  ><small>{{ x.sn }}</small>
                </td>
                <td>{{ x.order_sn }}</td>
                <td>
                  <em>{{ x.revision || '待核实' }}</em>
                </td>
                <td>{{ x.used_count ?? '—' }} / {{ x.free_limit ?? '—' }}</td>
                <td>
                  <button @click="run(() => detail(x))">核对承诺</button>
                  <button @click="ask(x)">咨询</button>
                </td>
              </tr>
            </tbody>
          </table>
          <p v-if="!state.items.length">未找到匹配的订单。</p>
        </div>
        <div class="panel">
          <h3>补寄记录 <small>仅模拟发货</small></h3>
          <div class="row" v-for="x in state.applications" :key="x.id">
            <b>#{{ x.id }} · {{ x.item_sn }}</b
            ><em>{{ labels[x.state] }}</em
            ><template v-if="x.state === 'PENDING' && owner"
              ><button @click="action('replacements/' + x.id + '/SENT')">确认寄出</button
              ><button @click="action('replacements/' + x.id + '/CANCELLED')">
                取消并退回次数
              </button></template
            >
          </div>
          <p v-if="!state.applications.length">尚无补寄记录</p>
        </div>
        <div class="shade" v-if="selected" @click.self="selected = null">
          <div class="drawer">
            <button class="right" @click="selected = null">关闭</button>
            <h2>核对服务承诺</h2>
            <p>{{ selected.goods_name }} · {{ selected.sn }}</p>
            <template v-if="advice">
              <h1>{{ labels[advice.decision] }}</h1>
              <article>{{ advice.evidence || '此订单没有历史承诺，请人工核实。' }}</article>
              <h3>证据路径</h3>
              <p>
                订单行 {{ selected.sn }} → SKU {{ selected.sku_id }} → {{ advice.revision || '未绑定' }}
              </p>
              <div v-for="l in graph?.links" :key="l.object_id">{{ l.subject }} → {{ l.object_id }}</div>
              <p>剩余 {{ advice.remaining ?? '—' }} 次，申请时重新核对订单状态。</p>
              <button
                v-if="owner && advice.decision === 'FREE'"
                class="primary"
                @click="
                  action(
                    'items/' + encodeURIComponent(selected.sn) + '/replacements?requestId=' + requestId,
                    {},
                    () => (selected = null),
                  )
                "
              >
                申请免费补寄
              </button>
            </template>
          </div>
        </div>
      </section>
      <section v-if="page === 1">
        <div class="panel">
          <h3>在售与历史规格</h3>
          <div class="row" v-for="x in state.products" :key="x.sku">
            <div class="grow">
              <b>{{ x.goods_name }}</b
              ><small
                >SKU {{ x.sku }} · 库存 {{ x.quantity }} ·
                {{ x.market_enable === 'UPPER' ? '在售' : '已下架' }}</small
              >
              <p>{{ x.evidence || '尚未发布服务承诺' }}</p>
            </div>
            <em>{{ x.revision || '未发布' }}{{ x.draft ? ' · 有草稿' : '' }}</em>
            <button
              v-if="edit"
              @click="
                rule = {
                  ...x,
                  expected: x.draft || 0,
                  quota: x.quota ?? x.free_limit ?? 0,
                  evidence: x.draftText || x.evidence || '',
                }
              "
            >
              编辑
            </button>
            <button
              v-if="owner && x.draft"
              @click="action('promises/' + x.sku + '/publish?expected=' + x.draft + '&base=' + x.base)"
            >
              发布
            </button>
            <button
              v-if="owner && x.revision"
              @click="action('demo-order?sku=' + x.sku, {}, () => activate(0))"
            >
              模拟下单
            </button>
          </div>
        </div>
        <div v-if="rule" class="shade" @click.self="rule = null">
          <div class="drawer">
            <h2>{{ rule.goods_name }}</h2>
            <p>发布仅影响后续订单。旧订单保留原条款。</p>
            <label>免费次数<input type="number" min="0" max="100" v-model.number="rule.quota" /></label
            ><label>服务承诺原文<textarea v-model="rule.evidence" /></label>
            <button
              class="primary"
              @click="action('promises/' + rule.sku + '/draft', rule, () => (rule = null))"
            >
              保存草稿
            </button>
            <button @click="rule = null">取消</button>
          </div>
        </div>
      </section>
      <section v-if="page === 2">
        <div class="panel">
          <button class="right primary" v-if="edit" @click="newDoc()">新增知识</button>
          <h3>资料目录 <small>审核通过后自动构建索引</small></h3>
          <div class="row" v-for="d in state.docs" :key="d.id">
            <div class="grow">
              <b>{{ d.title }}</b
              ><small
                >#{{ d.id }} · {{ d.scope }} {{ d.sku }} ·
                {{ d.visibility === 'PUBLIC' ? '公开' : '内部' }} · 第 {{ d.version }} 版</small
              >
              <p>{{ d.body.slice(0, 110) }}</p>
            </div>
            <em>{{ labels[d.status] || d.status }}</em>
            <button @click="run(async () => (historyRows = await api('documents/' + d.id + '/history')))">
              原文
            </button>
            <button v-if="edit" @click="newDoc(d)">修订</button>
            <button
              v-if="owner && d.status === 'DRAFT'"
              @click="action('documents/' + d.id + '/publish?version=' + d.version)"
            >
              审核发布
            </button>
            <button
              v-if="owner && d.live"
              @click="action('documents/' + d.id + '/withdraw?version=' + d.version)"
            >
              撤回
            </button>
          </div>
        </div>
        <div class="shade" v-if="doc || historyRows.length" @click.self="closeDocument">
          <div class="drawer">
            <button class="right" @click="closeDocument">关闭</button>
            <template v-if="doc"
              ><h2>编辑资料</h2>
              <label>标题<input v-model="doc.title" :disabled="!!doc.expected" /></label>
              <label
                >适用范围<select v-model="doc.scope" :disabled="!!doc.expected">
                  <option value="SKU">单个规格</option>
                  <option value="PRODUCT">所属商品</option>
                  <option value="CATEGORY">所属类目</option>
                  <option value="STORE">全店</option>
                </select></label
              >
              <label v-if="doc.scope !== 'STORE'"
                >参考 SKU<input
                  v-model="doc.sku"
                  :disabled="doc.scope === 'SKU' && !!doc.expected" /></label
              ><label
                >可见性<select v-model="doc.visibility" :disabled="!!doc.expected">
                  <option value="PUBLIC">公开 · 可用于回复</option>
                  <option value="INTERNAL">内部 · 仅商家查阅</option>
                </select></label
              >
              <div v-if="doc.scope !== 'STORE'">
                <button :disabled="busy || !doc.sku" @click="run(showScope)">核对适用范围</button>
                <p v-if="validScope">
                  {{ scopeCheck.goods_name }} · {{ scopeCheck[doc.scope.toLowerCase()] }}
                </p>
                <p v-else>
                  {{
                    doc.original
                      ? '原范围 ' + doc.original + '，请输入匹配的 SKU 核对。'
                      : '核对商品归属后即可提交。'
                  }}
                </p>
              </div>
              <label>正文<textarea v-model="doc.body" /></label
              ><button
                class="primary"
                :disabled="busy || !validScope"
                @click="action('documents', doc, () => (doc = null))"
              >
                提交审核
              </button></template
            >
            <template v-else
              ><h2>修订历史</h2>
              <article v-for="h in historyRows" :key="h.rev">
                <b>版本 {{ h.rev }} · {{ h.author }}</b
                ><button class="right" @click="downloadText('资料-v' + h.rev + '.txt', h.body)">
                  下载原文
                </button>
                <p>{{ h.body }}</p>
              </article></template
            >
          </div>
        </div>
      </section>
      <section v-if="page === 3">
        <div v-if="edit" class="panel">
          <a v-if="owner" class="right" href="/catalog.html" target="_blank" rel="noopener"
            >导入多规格商品 ↗</a
          >
          <h3>批量导入</h3>
          <p>单个文件限 4 MB。支持 PDF、UTF-8 文本和两列 Excel（首行表头，问题、答案）。</p>
          <div class="bar">
            <input v-model="sku" placeholder="SKU" /><input
              type="file"
              accept=".pdf,.txt,.xlsx"
              @change="file = $event.target.files[0]"
            /><button class="primary" :disabled="!file || busy" @click="uploadFile">上传资料</button>
          </div>
        </div>
        <div class="panel" v-if="jobPage">
          <button class="right" @click="run(exportErrors)" :disabled="busy">下载失败明细</button>
          <h3>{{ batch ? '批次 #' + batch + ' · ' + jobPage.parent.title : '任务记录' }}</h3>
          <p v-if="batch">文件解析状态 · {{ labels[jobPage.parent.state] }}，以下按非空数据行统计。</p>
          <div class="bar">
            <button v-if="batch" @click="showJobs()" :disabled="busy">返回全部任务</button>
            <button @click="showJobs(batch, false)" :class="{ primary: !failedOnly }" :disabled="busy">
              全部 {{ jobPage.summary.total }}
            </button>
            <button @click="showJobs(batch, true)" :class="{ primary: failedOnly }" :disabled="busy">
              仅失败 {{ jobPage.summary.failed }}
            </button>
            <span>已完成 {{ jobPage.summary.completed }} · 处理中 {{ jobPage.summary.pending }}</span>
          </div>
          <p v-if="!jobPage.rows.length">
            {{
              batch && !failedOnly ? '尚无分行记录，旧批次未保存行号或文件还未解析。' : '当前页没有任务'
            }}
          </p>
          <div class="row" v-for="j in jobPage.rows" :key="j.id">
            <b class="grow">#{{ j.id }}　{{ j.title }}</b>
            <small v-if="j.sheet_row">第 {{ j.sheet_row }} 行</small>
            <small>{{ j.kind }} · 已执行 {{ j.epoch }} 次</small>
            <em :class="{ bad: j.state === 'FAILED' }">{{
              j.kind === 'XLSX' && j.state === 'DONE' ? '解析完成' : labels[j.state]
            }}</em>
            <small>{{ j.error }}</small>
            <button
              v-if="edit && !j.batch_id && ['PDF', 'TXT', 'XLSX'].includes(j.kind)"
              :disabled="busy"
              @click="run(() => downloadOriginal(j))"
            >
              下载原件
            </button>
            <button
              v-if="j.kind === 'XLSX' || (!batch && j.batch_id)"
              :disabled="busy"
              @click="showJobs(j.batch_id || j.id)"
            >
              查看批次
            </button>
            <button
              v-if="edit && j.state === 'FAILED' && (j.kind !== 'INDEX' || owner)"
              :disabled="busy"
              @click="action('jobs/' + j.id + '/retry')"
            >
              重新执行
            </button>
          </div>
          <div class="bar">
            <button :disabled="busy || cursors.length === 1" @click="run(() => turnJobs(false))">
              上一页
            </button>
            <span>第 {{ cursors.length }} 页</span>
            <button :disabled="busy || !jobPage.next" @click="run(() => turnJobs(true))">下一页</button>
          </div>
        </div>
      </section>
      <section v-if="page === 4">
        <div class="panel">
          <h3>客服辅助回复</h3>
          <div class="bar">
            <label>订单行（可留空）<input v-model="item" placeholder="A1" /></label
            ><label>SKU<input v-model="sku" /></label
            ><label
              >检索策略<select v-model="mode">
                <option value="hybrid">混合检索</option>
                <option value="bm25">关键词</option>
                <option value="vector">向量</option>
              </select></label
            >
          </div>
          <textarea v-model="question"></textarea
          ><button
            class="primary"
            :disabled="busy"
            @click="
              run(async () => {
                answer = null
                results = []
                answer = await api('assist', { sku, item, question })
              })
            "
          >
            生成回复草稿
          </button>
          <button
            @click="
              run(async () => {
                answer = null
                results = (await api('search', { sku, question, mode })).hits
                if (!results.length) tip('没有命中资料')
              })
            "
          >
            查找店内资料
          </button>
        </div>
        <div v-if="answer" class="panel">
          <em>{{ answer.source }}</em>
          <h2>{{ answer.answer }}</h2>
          <p>{{ answer.tools.join(' → ') }}</p>
          <article v-if="answer.citation">
            <button
              v-if="answer.citation.doc"
              class="right"
              @click="run(() => inspectCitation(answer.citation))"
            >
              定位原文
            </button>
            版本 {{ answer.citation.revision }} · {{ answer.citation.title }}　{{
              answer.citation.evidence || answer.citation.content
            }}
          </article>
        </div>
        <article v-for="r in results" :key="r.doc + '_' + r.chunk">
          <button class="right" @click="run(() => inspectCitation(r))">定位原文</button
          ><b>{{ r.title }} · V{{ r.revision }}</b>
          <p>{{ r.content }}</p>
        </article>
        <div v-if="source" class="shade" @click.self="source = null">
          <div class="drawer">
            <button class="right" @click="source = null">关闭</button>
            <h2>{{ source.title }}</h2>
            <small
              >版本 {{ source.revision }} · 片段 {{ source.chunk + 1 }} · 原文位置
              {{ source.start + 1 }}–{{ source.end }}</small
            >
            <p class="passage">
              {{ source.body.slice(0, source.start) }}<mark>{{ source.content }}</mark
              >{{ source.body.slice(source.end) }}
            </p>
          </div>
        </div>
      </section>
      <section v-if="page === 5">
        <div class="panel">
          <h3>需人工复核</h3>
          <div v-for="q in state.feedback" class="row" :key="q.id">
            <b class="grow">{{ q.question }}</b
            ><small>{{ q.reason }}</small
            ><button v-if="edit && !q.resolved" @click="action('feedback/' + q.id + '/resolve')">
              标为已处理</button
            ><em v-else>{{ q.resolved ? '已处理' : '待处理' }}</em>
          </div>
        </div>
        <div class="panel">
          <h3>操作日志</h3>
          <div v-for="e in state.events" class="row">
            <b>{{ e.action }}</b
            ><span class="grow">{{ e.ref }}</span
            ><small>员工 {{ e.actor }}　{{ e.created_at }}</small>
          </div>
        </div>
      </section>
      <section v-if="page === 6">
        <div class="panel">
          <form class="bar" @submit.prevent="run(() => fetchHistory())">
            <select v-model="historyArea" :disabled="busy" @change="run(() => fetchHistory())">
              <option v-for="(name, k) in sections" :value="k">{{ name }}</option>
            </select>
            <input v-model="historyQuery" placeholder="输入编号、名称或关键词" maxlength="100" /><button
              class="primary"
              :disabled="busy"
            >
              筛选记录
            </button>
          </form>
          <template v-if="historyPage">
            <div class="row" v-for="row in historyPage.rows" :key="row.id">
              <div class="grow">
                <b>{{ row.title }}</b
                ><small>#{{ row.id }} · {{ row.detail }}</small>
              </div>
              <button
                v-if="historyArea === 'feedback' && edit && !row.resolved"
                @click="action('feedback/' + row.id + '/resolve')"
              >
                标为已处理
              </button>
              <button
                v-if="historyArea === 'applications' && owner && row.state === 'PENDING'"
                @click="action('replacements/' + row.id + '/CANCELLED')"
              >
                取消补寄
              </button>
              <button
                v-if="historyArea === 'docs'"
                @click="
                  run(async () => {
                    historyRows = await api('documents/' + row.id + '/history')
                    page = 2
                  })
                "
              >
                修订历史
              </button>
            </div>
            <p v-if="!historyPage.rows.length">未找到符合条件的记录</p>
            <div class="bar">
              <button :disabled="busy || historyStack.length === 1" @click="run(() => fetchHistory(-1))">
                上一页</button
              >第 {{ historyStack.length }} 页<button
                :disabled="busy || !historyPage.next"
                @click="run(() => fetchHistory(1))"
              >
                下一页
              </button>
            </div>
          </template>
        </div>
      </section>
      <section v-if="page === 7 && owner && ops">
        <div class="panel">
          <h3>工作台授权</h3>
          <p>
            仅管理本店员工。将运营降为客服或撤销授权后，尚未完成的资料导入将停止。已发布资料保持原状。
          </p>
          <div class="row" v-for="s in ops.staff" :key="s.member">
            <div class="grow">
              <b>{{ s.name }}</b
              ><small>{{ s.member }} · {{ roles[s.role] || '未授权' }}</small>
            </div>
            <select v-model="s.next">
              <option value="editor">运营</option>
              <option value="agent">客服</option>
              <option value="none">撤销授权</option>
            </select>
            <button
              :disabled="busy || s.role === s.next"
              @click="action('operations/role', { member: s.member, expected: s.role, role: s.next })"
            >
              保存授权
            </button>
          </div>
        </div>
        <form class="panel" @submit.prevent="action('operations/settings', ops.settings)">
          <h3>店铺限流与失败重试</h3>
          <p>按店铺统一计数。执行次数上限用于后续上传、索引和手动重试，格式错误需更正文件。</p>
          <label v-for="[key, title, max] in configFields"
            >{{ title }}（1–{{ max }}）<input
              type="number"
              min="1"
              :max="max"
              required
              v-model.number="ops.settings[key]"
          /></label>
          <button class="primary" :disabled="busy">保存配置</button>
        </form>
      </section>
      <section v-if="page === 8 && owner" class="sandbox">
        <div class="panel">
          <h3>本地模拟交易</h3>
          <p>仅使用演示店铺数据。不会扣款、寄件或发起实际退款。模拟订单独立记录，不能操作买家订单。</p>
          <div class="sandbox-actions">
            <form @submit.prevent="run(createLab)" class="row">
              <label class="grow">在售 SKU<input v-model.trim="labSku" required /></label>
              <button class="primary" :disabled="busy">创建模拟订单</button>
            </form>
            <form @submit.prevent="run(() => inspectLab(lookup))" class="row">
              <label class="grow"
                >沙箱订单行号<input v-model.trim="lookup" required placeholder="SB 开头的订单行号"
              /></label>
              <button :disabled="busy">查询流水</button>
            </form>
          </div>
        </div>
        <div class="panel" v-if="lab">
          <em class="right">{{ progress[lab.order.state] }}</em>
          <h2>¥ {{ (lab.order.amount_fen / 100).toFixed(2) }}</h2>
          <p>{{ lab.order.item_sn }}　{{ lab.order.tracking }}</p>
          <button
            v-for="kind in transitions[lab.order.state]"
            :key="kind"
            :disabled="busy"
            @click="run(() => sendEvent(kind))"
          >
            {{ events[kind] }}
          </button>
          <h3>回调记录</h3>
          <p v-if="!lab.events.length">暂未收到回调</p>
          <div v-for="event in lab.events" :key="event.event_id" class="row">
            <strong>{{ events[event.kind] }}</strong
            ><small class="grow">{{ event.event_id }}</small>
            <span>{{ event.tracking || '¥ ' + (event.amount_fen / 100).toFixed(2) }}</span>
            <em>{{ progress[event.resulting_state] }}</em>
          </div>
        </div>
      </section>
    </main>
  </div>
</template>
<style>
.passage {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 2;
}
mark {
  background: #fce9a9;
  color: inherit;
}
* {
  box-sizing: border-box;
}
body {
  margin: 0;
  font:
    14px/1.6 -apple-system,
    BlinkMacSystemFont,
    'PingFang SC',
    sans-serif;
  color: #192e39;
  background: #f4f6f8;
}
button,
input,
select,
textarea {
  font: inherit;
  color: inherit;
  background: white;
  border: 1px solid #d8e0e4;
  border-radius: 7px;
  padding: 8px 13px;
  max-width: 100%;
}
button {
  cursor: pointer;
  white-space: nowrap;
}
button:hover {
  border-color: #11786a;
  color: #11786a;
}
button:disabled {
  opacity: 0.55;
}
button.primary {
  color: white;
  background: #107664;
  border-color: #107664;
}
button.primary:hover {
  background: #0b594c;
}
.layout {
  display: grid;
  grid-template-columns: 212px minmax(0, 1fr);
  min-height: 100vh;
}
main {
  width: 100%;
  max-width: 1350px;
  margin: auto;
  padding: 36px 4.5%;
  align-self: start;
  margin-top: 0;
}
aside {
  position: sticky;
  top: 0;
  height: 100vh;
  background: #132e36;
  padding: 28px 15px;
  color: white;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
strong {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 18px;
  padding: 0 9px;
}
i {
  background: #82e4bc;
  color: #10362d;
  display: inline-grid;
  place-items: center;
  border-radius: 10px;
  width: 35px;
  height: 35px;
  font-size: 22px;
  font-style: normal;
}
aside small {
  margin: 38px 12px 6px;
  color: #96adb3;
}
aside button {
  display: flex;
  gap: 15px;
  align-items: center;
  padding: 12px 14px;
  color: #d2e0e4;
  background: none;
  border: none;
  text-align: left;
  font-weight: 500;
}
aside span {
  font-size: 11px;
  opacity: 0.6;
}
aside button.active,
aside button:hover {
  background: #28504e;
  color: #adf7d8;
}
.profile {
  margin-top: auto;
  border-top: 1px solid #ffffff24;
  padding: 20px 12px 0;
}
.profile p {
  color: #94a9af;
  font-size: 12px;
  margin: 5px 0;
}
.profile button {
  padding: 8px 0;
}
header,
.bar,
.row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
header {
  justify-content: space-between;
  margin-bottom: 24px;
}
h1 {
  font-size: 28px;
  margin: 4px 0 0;
  letter-spacing: -0.5px;
}
h2 {
  font-size: 20px;
}
h3 {
  margin: 0 0 18px;
  font-size: 17px;
}
p {
  color: #617380;
  line-height: 1.75;
  overflow-wrap: anywhere;
}
small {
  display: block;
  color: #738692;
  font-size: 12px;
}
h3 small {
  display: inline;
  margin-left: 10px;
  font-weight: 400;
}
.metrics {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 16px;
}
.metrics b {
  display: block;
  font-size: 28px;
  color: #152c32;
}
article,
.panel,
.login {
  background: white;
  padding: 22px 24px;
  border: 1px solid #e2e7eb;
  border-radius: 12px;
  margin-bottom: 18px;
}
article {
  color: #607780;
}
article:first-child {
  background: #e0f4eb;
  color: #145b47;
  border-color: #d0ebdf;
}
.panel {
  overflow: auto;
}
table {
  width: 100%;
  border-collapse: collapse;
  text-align: left;
  white-space: nowrap;
}
th {
  background: #f5f7f8;
  color: #637884;
  font-weight: 500;
}
td,
th {
  padding: 12px;
}
td,
.row {
  border-bottom: 1px solid #e7ecee;
}
td button,
.row button {
  font-size: 13px;
  padding: 5px 10px;
}
tr:hover {
  background: #fcfdfd;
}
em {
  color: #15715c;
  background: #e4f4ec;
  padding: 4px 9px;
  border-radius: 5px;
  font-size: 12px;
  font-style: normal;
}
em.bad {
  background: #fff2e7;
  color: #a24614;
}
.row {
  padding: 16px 0;
}
.row p {
  margin: 6px 0 0;
}
.row:last-child {
  border: none;
}
.grow {
  flex: 1;
  min-width: 130px;
  overflow-wrap: anywhere;
}
.right {
  float: right;
}
.gate {
  display: grid;
  place-items: center;
  min-height: 100vh;
  max-width: none;
  background: #e4f2ec;
}
.login {
  max-width: 420px;
  padding: 40px;
  box-shadow: 0 18px 60px #153d3610;
}
.login strong {
  padding: 0;
  margin-bottom: 34px;
}
.login button {
  width: 100%;
  margin-top: 8px;
}
.shade {
  position: fixed;
  inset: 0;
  background: #11282f60;
  display: flex;
  justify-content: flex-end;
  z-index: 10;
}
.drawer {
  background: white;
  width: min(510px, 100vw);
  padding: 32px;
  overflow: auto;
}
.drawer p {
  white-space: pre-line;
}
label {
  display: block;
  font-size: 13px;
  color: #516770;
  margin-bottom: 18px;
}
label input,
label select,
textarea {
  display: block;
  width: 100%;
  margin-top: 6px;
  color: #142c35;
  font-size: 14px;
}
textarea {
  height: 145px;
  resize: vertical;
  margin-bottom: 16px;
}
.toast {
  position: fixed;
  z-index: 30;
  top: 20px;
  left: 50%;
  transform: translateX(-50%);
  background: #15343b;
  color: white;
  padding: 10px 22px;
  border-radius: 9px;
}
aside {
  overflow-y: auto;
}
.sandbox-actions {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(320px, 100%), 1fr));
  gap: 12px 32px;
}
.sandbox-actions form.row {
  align-items: end;
  border: 0;
  padding: 6px 0;
}
.sandbox-actions label {
  margin-bottom: 0;
  min-width: 150px;
}
.sandbox .row strong {
  font-size: 15px;
  padding: 0;
}
.sandbox .row small {
  overflow-wrap: anywhere;
}
.sandbox .panel h2 {
  margin-top: 0;
}
.sandbox .panel .row {
  padding-block: 10px;
}
.sandbox-actions button {
  min-height: 40px;
}
@media (max-width: 820px) {
  .layout {
    display: block;
  }
  aside {
    position: static;
    height: auto;
    flex-direction: row;
    overflow: auto;
    padding: 8px;
    align-items: center;
  }
  aside strong,
  aside small,
  aside span,
  .profile p,
  .profile b {
    display: none;
  }
  .profile {
    margin: 0;
    padding: 0;
    border: none;
  }
  aside button {
    padding: 9px;
  }
  main {
    padding: 20px 14px;
  }
  .panel,
  article {
    padding: 14px;
  }
  .metrics {
    gap: 6px;
  }
  .metrics article {
    font-size: 12px;
    padding: 10px;
  }
  .bar {
    gap: 5px;
  }
  .bar input {
    max-width: 74vw;
  }
  .row {
    gap: 8px;
  }
}
</style>
