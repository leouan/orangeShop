const { api, amount, requestKey, showError } = require('../../lib/api');

Page({
  data: { quantity: 0, regionColumns: [[], [], []], regionIndex: [0, 0, 0], regionLabel: '',
    name: '', phone: '', address: '',
    quote: null, error: '', loading: true, busy: false, privacy: '', agreed: false },

  async onLoad(params) {
    const id = Number(params.sku);
    const quantity = Number(params.quantity);
    try {
      if (!Number.isInteger(id) || id < 1 || !Number.isInteger(quantity) || quantity < 1) {
        throw new Error('请返回商品页选择重量和箱数');
      }
      const [product, quote, regions] = await Promise.all([
        api('/product'), api('/quote', 'POST', { skuId: id, quantity }), api('/regions')
      ]);
      this.regions = regions;
      this.showRegionOptions([0, 0, 0]);
      this.setData({
        quantity, privacy: product.product.privacy,
        quote: { ...quote, unit: amount(quote.unitPrice), due: amount(quote.total) }
      });
    } catch (error) {
      this.setData({ error: error.message });
    } finally {
      this.setData({ loading: false });
    }
  },

  onField(event) {
    this.setData({ [event.currentTarget.dataset.field]: event.detail.value });
  },

  showRegionOptions(indices) {
    const [provinceAt, cityAt] = indices;
    const province = this.regions[provinceAt];
    const city = province.cities[cityAt];
    const noDistrict = city.districts.length === 1 && city.districts[0] === city.name;
    this.setData({
      regionIndex: indices,
      regionColumns: [
        this.regions.map(item => item.name),
        province.cities.map(item => item.name),
        noDistrict ? ['不分区县'] : city.districts
      ]
    });
  },

  changeRegionColumn(event) {
    const { column, value } = event.detail;
    const indices = this.data.regionIndex.map((index, at) => {
      if (at < column) return index;
      return at === column ? value : 0;
    });
    this.showRegionOptions(indices);
  },

  selectRegion(event) {
    const [provinceAt, cityAt, districtAt] = event.detail.value;
    const province = this.regions[provinceAt];
    const city = province.cities[cityAt];
    this.region = { province: province.name, city: city.name, district: city.districts[districtAt] };
    this.confirmedRegionIndex = event.detail.value;
    this.showRegionOptions(this.confirmedRegionIndex);
    this.setData({ regionLabel: [...new Set(Object.values(this.region))].join(' ') });
  },

  resetRegionPicker() {
    this.showRegionOptions(this.confirmedRegionIndex || [0, 0, 0]);
  },

  async submit() {
    const { quantity, quote, name, phone, address, busy, privacy, agreed } = this.data;
    if (!quote || busy) return;
    if (!name.trim() || !/^1\d{10}$/.test(phone) || !this.region || !address.trim()) {
      showError(new Error('请填写完整的收货人、手机号和地址'));
      return;
    }
    if (privacy && !agreed) {
      showError(new Error('请阅读并同意隐私说明'));
      return;
    }
    const recipient = { name: name.trim(), phone, ...this.region, address: address.trim() };
    const order = { skuId: quote.skuId, quantity, recipient, quotedTotal: quote.total };
    const signature = JSON.stringify(order);
    if (this.submissionSignature !== signature) {
      this.submissionSignature = signature;
      this.submissionKey = requestKey();
    }
    this.setData({ busy: true });
    try {
      const placed = await api('/orders', 'POST', { ...order, requestKey: this.submissionKey }, true);
      await new Promise((resolve, reject) => wx.redirectTo({
        url: '/pages/order/index?id=' + placed.id + '&pay=1', success: resolve, fail: reject
      }));
    } catch (error) {
      showError(error);
      if (error.status === 409) this.setData({ error: error.message });
    } finally {
      this.setData({ busy: false });
    }
  },

  acceptPrivacy(event) { this.setData({ agreed: event.detail.value.includes('agreed') }); },
  showPrivacy() { this.setData({ privacyOpen: !this.data.privacyOpen }); }
});
