const form = document.querySelector('#purchase-form');
const weights = document.querySelector('#weight-options');
const count = form.elements.quantity;
const { province, city, district } = form.elements;
const pay = document.querySelector('#pay-button');
const notice = document.querySelector('#sales-notice');
const errorBox = document.querySelector('#form-error');
const receipt = document.querySelector('#receipt');
const decrement = document.querySelector('#decrease');
const maxCents = 2147483647;

let catalog;
let regions = [];
let busy = false;
let pending;
let token = sessionStorage.getItem('orange-preview:token');

function money(cents) {
  return '¥' + (cents / 100).toFixed(2);
}

async function api(path, data, authenticated) {
  const headers = data === undefined ? {} : { 'Content-Type': 'application/json' };
  if (authenticated) headers.Authorization = 'Bearer ' + token;
  const response = await fetch('/api' + path, {
    method: data === undefined ? 'GET' : 'POST', headers,
    body: data === undefined ? undefined : JSON.stringify(data), cache: 'no-store'
  });
  const result = await response.json();
  if (!response.ok) {
    const error = new Error(result.message || '操作未完成，请稍后重试');
    error.status = response.status;
    throw error;
  }
  return result;
}

async function signIn() {
  let buyer = sessionStorage.getItem('orange-preview:buyer');
  if (!buyer) {
    buyer = 'demo-web-' + crypto.randomUUID();
    sessionStorage.setItem('orange-preview:buyer', buyer);
  }
  token = (await api('/session', { code: buyer })).token;
  sessionStorage.setItem('orange-preview:token', token);
}

async function customerApi(path, data) {
  if (!token) await signIn();
  try {
    return await api(path, data, true);
  } catch (error) {
    if (error.status !== 401) throw error;
    await signIn();
    return api(path, data, true);
  }
}

function selectedOption() {
  const id = Number(new FormData(form).get('weight'));
  return catalog?.options.find(option => option.id === id);
}

function updateAmount() {
  const option = selectedOption();
  const quantity = Number(count.value);
  const total = option?.price * quantity;
  const valid = option && Number.isInteger(quantity) && quantity > 0 && total <= maxCents;
  document.querySelector('#total').textContent = valid ? money(total) : '—';
  pay.disabled = busy || !catalog?.product.selling || !valid;
  decrement.disabled = !Number.isFinite(quantity) || quantity <= 1;
}

function setOptions(select, placeholder, options) {
  select.replaceChildren(new Option(placeholder, ''), ...options);
  select.disabled = options.length === 0;
}

function selectedCities() {
  return regions.find(region => region.name === province.value)?.cities || [];
}

function updateDistricts() {
  const selected = selectedCities().find(item => item.name === city.value);
  const districts = selected?.districts || [];
  const noDistrict = districts.length === 1 && districts[0] === city.value;
  setOptions(district, '选择区／县', districts.map(name => new Option(noDistrict ? '不分区县' : name, name)));
  if (noDistrict) district.value = districts[0];
}

function updateCities() {
  const cities = selectedCities();
  setOptions(city, '选择城市', cities.map(item => new Option(item.name, item.name)));
  if (cities.length === 1 && cities[0].name === province.value) city.value = cities[0].name;
  updateDistricts();
}

province.addEventListener('change', updateCities);
city.addEventListener('change', updateDistricts);

async function loadCatalog() {
  try {
    const oldWeight = selectedOption()?.id;
    const result = await api('/product');
    if (!result.demo) throw new Error('顾客预览当前不可用');
    catalog = result;
    document.querySelector('#product-name').textContent = result.product.name;
    document.querySelector('#product-subtitle').textContent = result.product.subtitle;
    document.querySelector('#product-description').textContent = result.product.description;
    const photo = document.querySelector('#product-photo');
    photo.hidden = !result.imageUrl;
    if (result.imageUrl && photo.getAttribute('src') !== result.imageUrl) photo.src = result.imageUrl;
    weights.replaceChildren(...result.options.map(option => {
      const card = document.createElement('label');
      card.className = 'weight';
      const radio = document.createElement('input');
      radio.type = 'radio';
      radio.name = 'weight';
      radio.value = option.id;
      radio.checked = option.id === (oldWeight ?? result.options[0].id);
      const title = document.createElement('strong');
      title.textContent = option.name;
      const price = document.createElement('span');
      price.textContent = money(option.price) + ' / 箱';
      card.append(radio, title, price);
      return card;
    }));
    if (regions.length === 0) {
      regions = await api('/regions');
      setOptions(province, '选择省份', regions.map(item => new Option(item.name, item.name)));
    }
    notice.textContent = '暂时无货';
    notice.hidden = result.product.selling;
    document.querySelector('#weight-group').disabled = !result.product.selling;
    document.querySelector('#recipient-group').disabled = !result.product.selling;
  } catch (error) {
    notice.textContent = error.message;
    notice.hidden = false;
  } finally {
    updateAmount();
  }
}

form.addEventListener('input', updateAmount);
decrement.addEventListener('click', () => {
  count.value = Math.max(1, Number(count.value) - 1);
  updateAmount();
});
document.querySelector('#increase').addEventListener('click', () => {
  count.value = Math.max(1, Number(count.value) + 1);
  updateAmount();
});

form.addEventListener('submit', async event => {
  event.preventDefault();
  if (busy || pay.disabled) return;
  const option = selectedOption();
  const quantity = Number(count.value);
  const recipient = {
    name: form.elements.receiver.value.trim(), phone: form.elements.phone.value.trim(),
    province: province.value, city: city.value, district: district.value, address: form.elements.address.value.trim()
  };
  errorBox.hidden = true;
  if (!recipient.name || !recipient.province || !recipient.city || !recipient.district || !recipient.address) {
    errorBox.textContent = '请选择省、市、区／县，并填写收货人和详细地址';
    errorBox.hidden = false;
    return;
  }

  busy = true;
  pay.textContent = '处理中…';
  updateAmount();
  try {
    const payload = { skuId: option.id, quantity, recipient, quotedTotal: option.price * quantity };
    const key = JSON.stringify(payload);
    if (pending?.key !== key) {
      const quote = await api('/quote', { skuId: option.id, quantity });
      if (quote.total !== payload.quotedTotal) throw new Error('应付金额已更新，请重新确认');
      pending = { key, requestKey: crypto.randomUUID() };
    }
    const order = await customerApi('/orders', { ...payload, requestKey: pending.requestKey });
    const path = '/orders/' + order.id;
    const result = order.paymentStatus === '已付款' ? await customerApi(path)
      : await customerApi(path + '/demo-pay', {});
    if (result.summary.paymentStatus !== '已付款') {
      pending = undefined;
      throw new Error('这笔订单已关闭，请重新提交');
    }
    document.querySelector('#receipt-order').textContent = result.summary.id;
    document.querySelector('#receipt-product').textContent = result.summary.skuName + ' × ' + result.summary.quantity + ' 箱';
    document.querySelector('#receipt-amount').textContent = money(result.summary.paidAmount);
    pending = undefined;
    form.hidden = true;
    receipt.hidden = false;
    receipt.focus();
  } catch (error) {
    errorBox.textContent = error.message;
    errorBox.hidden = false;
    if (error.status === 409) await loadCatalog();
  } finally {
    busy = false;
    pay.textContent = '模拟付款';
    updateAmount();
  }
});

document.querySelector('#buy-again').addEventListener('click', () => {
  receipt.hidden = true;
  form.hidden = false;
  form.reset();
  updateCities();
  loadCatalog();
});
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && !busy && !form.hidden) loadCatalog();
});
loadCatalog();
