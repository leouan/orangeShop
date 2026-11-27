const { api, amount, config, contactShop } = require('../../lib/api');

const demoImage = '/assets/oranges.jpg';

Page({
  data: {
    loading: true, checkingSale: false, error: '', product: null,
    imageUrl: '', demo: false, options: [], selected: null, quantity: 1, limit: 0, shopContact: null
  },
  onShow() { this.load(); },

  async load() {
    try {
      const data = await api('/product');
      const options = data.options.map(option => ({ ...option, displayPrice: amount(option.price) }));
      const selected = options.find(option => this.data.selected && option.id === this.data.selected.id) || options[0];
      const limit = selected ? Math.floor(2147483647 / selected.price) : 0;
      let imageUrl = data.demo ? demoImage : '';
      if (data.product.customImage && data.imageUrl) imageUrl = config.baseUrl + data.imageUrl;
      this.setData({
        product: data.product, imageUrl, demo: data.demo,
        options, selected: selected || null, limit, quantity: Math.max(1, Math.min(limit, this.data.quantity)), error: ''
      });
    } catch (error) {
      this.setData({ error: error.message });
    } finally {
      this.setData({ loading: false });
    }
  },

  onImageError(event) {
    if (event.currentTarget.dataset.src !== this.data.imageUrl) return;
    this.setData({ imageUrl: this.data.demo && this.data.imageUrl !== demoImage ? demoImage : '' });
  },

  selectWeight(event) {
    const selected = this.data.options.find(option => option.id === Number(event.currentTarget.dataset.id));
    if (!selected) return;
    const limit = Math.floor(2147483647 / selected.price);
    this.setData({ selected, limit, quantity: Math.min(this.data.quantity, limit) });
  },

  changeQuantity(event) {
    const quantity = this.data.quantity + Number(event.currentTarget.dataset.step);
    if (quantity >= 1 && quantity <= this.data.limit) this.setData({ quantity });
  },

  async buy() {
    const { checkingSale, product } = this.data;
    if (checkingSale || !product || !product.selling || !this.data.selected || this.data.error) return;

    this.setData({ checkingSale: true });
    try {
      await this.load();
      const { product: currentProduct, selected, quantity, error } = this.data;
      if (error || !currentProduct.selling || !selected) return;
      wx.navigateTo({ url: '/pages/checkout/index?sku=' + selected.id + '&quantity=' + quantity });
    } finally {
      this.setData({ checkingSale: false });
    }
  },

  orders() { wx.navigateTo({ url: '/pages/orders/index' }); },

  contact() {
    const content = this.data.product && this.data.product.contact || '';
    const match = /\b1[3-9]\d{9}\b/.exec(content);
    if (!match) return contactShop(content);

    const phone = match[0];
    const lineStart = content.lastIndexOf('\n', match.index) + 1;
    this.setData({
      shopContact: {
        owner: content.slice(0, lineStart).trim(),
        label: content.slice(lineStart, match.index).trim(),
        phone,
        note: content.slice(match.index + phone.length).trim()
      }
    });
  },

  closeContact() { this.setData({ shopContact: null }); },

  callShop() {
    const { shopContact } = this.data;
    if (!shopContact) return;
    wx.makePhoneCall({
      phoneNumber: shopContact.phone,
      fail({ errMsg = '' } = {}) {
        if (!/cancel/i.test(errMsg)) wx.showToast({ title: '暂时无法打开拨号', icon: 'none' });
      }
    });
  },

  onShareAppMessage() {
    const product = this.data.product;
    return { title: product ? product.name + ' · 橙心小蔡' : '橙心小蔡', path: '/pages/product/index' };
  }
});
