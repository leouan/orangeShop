document.querySelector('[data-back]')?.addEventListener('click', () => history.back());

const pageNumber = document.querySelector('.pager-jump input[name="pageNumber"]');
pageNumber?.addEventListener('blur', () => {
    if (!pageNumber.checkValidity()) {
        pageNumber.value = pageNumber.defaultValue;
        return;
    }
    if (pageNumber.valueAsNumber !== Number(pageNumber.defaultValue)) {
        pageNumber.value = String(pageNumber.valueAsNumber);
        pageNumber.form.requestSubmit();
    }
});

const exportSelectionKey = 'merchant-order-export-selection';
const resetExportSelection = () => sessionStorage.removeItem(exportSelectionKey);
document.querySelector('.export-form')?.addEventListener('submit', resetExportSelection);
document.querySelector('[data-reset-export]')?.addEventListener('click', resetExportSelection);

document.querySelectorAll('.order-column-filter select').forEach(filter => {
    filter.addEventListener('change', () => {
        if (filter.form.id === 'export-status-query') resetExportSelection();
        filter.form.requestSubmit();
    });
});

function confirmExport(message, orderIds) {
    const dialog = document.querySelector('.export-confirm');
    dialog.querySelector('#export-confirm-message').textContent = message;
    const list = dialog.querySelector('.export-confirm-orders');
    list.replaceChildren();
    for (const id of orderIds) {
        const item = document.createElement('li');
        item.textContent = id;
        list.append(item);
    }
    dialog.returnValue = '';
    return new Promise((resolve) => {
        dialog.addEventListener('close', () => resolve(dialog.returnValue === 'confirm'), { once: true });
        dialog.showModal();
    });
}

const exportForm = document.querySelector('#export-download');
if (exportForm) {
    const boxes = Array.from(document.querySelectorAll('input[form="export-download"][name="orderIds"]'));
    const toggle = document.querySelector('#export-toggle');
    const count = document.querySelector('#export-selected-count');
    const query = JSON.stringify([exportForm.action, exportForm.elements.from.value,
        exportForm.elements.to.value, exportForm.dataset.exportStatus || '']);
    let selections = new Map();

    const allChecked = () => boxes.every(box => box.checked);
    const selectedIds = () => [...selections.keys()].filter(id => selections.get(id));
    const saveSelections = () => {
        sessionStorage.setItem(exportSelectionKey, JSON.stringify({ query, orders: [...selections] }));
        if (toggle) toggle.textContent = allChecked() ? '取消本页全部勾选' : '勾选本页全部';
        count.textContent = `已勾选 ${selectedIds().length} 笔`;
    };
    const rememberPage = () => {
        boxes.forEach(box => selections.set(box.value, box.checked));
        saveSelections();
    };
    const restoreSelections = () => {
        const previous = JSON.parse(sessionStorage.getItem(exportSelectionKey));
        selections = new Map(previous?.query === query ? previous.orders : []);
        boxes.forEach(box => { box.checked = selections.get(box.value) ?? box.defaultChecked; });
        rememberPage();
    };

    toggle?.addEventListener('click', () => {
        const checked = !allChecked();
        boxes.forEach(box => { box.checked = checked; });
        rememberPage();
    });
    boxes.forEach(box => box.addEventListener('change', rememberPage));
    window.addEventListener('pageshow', restoreSelections);
    restoreSelections();

    exportForm.addEventListener('submit', async (event) => {
        event.preventDefault();
        const formData = new FormData(exportForm);
        const orderIds = selectedIds();
        const message = exportForm.querySelector('.export-message');
        const button = exportForm.querySelector('button[type="submit"]');
        message.textContent = '';
        if (!orderIds.length) {
            message.textContent = '请至少勾选一笔订单。';
            return;
        }
        formData.delete('orderIds');
        orderIds.forEach(id => formData.append('orderIds', id));

        button.disabled = true;
        try {
            const send = () => fetch(exportForm.action, { method: 'POST', body: new URLSearchParams(formData) });
            let response = await send();
            if (response.status === 409) {
                const conflict = await response.json();
                if (!conflict.confirmVersion) {
                    message.textContent = conflict.message;
                    return;
                }
                if (!(await confirmExport(conflict.message, conflict.exportedOrderIds))) return;
                formData.set('confirmedVersion', conflict.confirmVersion);
                response = await send();
            }
            if (response.redirected) {
                window.location.assign(response.url);
                return;
            }
            if (!response.ok || !response.headers.has('Content-Disposition')) {
                message.textContent = response.status === 409
                    ? '导出状态已变化，请重新查询后再确认。'
                    : '暂时无法下载收货清单，请重新查询后再试。';
                return;
            }

            const url = URL.createObjectURL(await response.blob());
            const download = document.createElement('a');
            download.href = url;
            download.download = '收货清单.xlsx';
            document.body.append(download);
            download.click();
            download.remove();

            orderIds.forEach(id => selections.set(id, false));
            boxes.forEach(box => { box.checked = selections.get(box.value) ?? box.defaultChecked; });
            saveSelections();
            window.setTimeout(() => {
                URL.revokeObjectURL(url);
                window.location.reload();
            }, 300);
        } catch {
            message.textContent = '暂时无法下载收货清单，请重新查询后再试。';
        } finally {
            button.disabled = false;
        }
    });
}
