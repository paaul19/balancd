// Pulsar un gasto abre un modal: primero se elige la categoría y, si tiene subcategorías,
// después la subcategoría. Al elegir se envía el formulario y el gasto sale de la lista.
document.addEventListener('DOMContentLoaded', function () {
    var modal = document.getElementById('scModal');
    if (!modal) return;
    var form = document.getElementById('scForm');
    var input = document.getElementById('scCategoria');
    var titulo = document.getElementById('scModalTitulo');
    var asunto = document.getElementById('scModalAsunto');
    var stepCats = document.getElementById('scStepCats');
    var stepSubs = document.getElementById('scStepSubs');
    var back = document.getElementById('scBack');
    var baseAction = form.getAttribute('action').replace(/\/0$/, '');
    var enviando = false;

    function verCategorias() {
        titulo.textContent = 'Elige una categoría';
        stepCats.hidden = false;
        stepSubs.hidden = true;
        back.hidden = true;
        stepSubs.querySelectorAll('.sc-subs').forEach(function (el) { el.hidden = true; });
    }

    function verSubcategorias(catId, catNombre) {
        titulo.textContent = catNombre;
        stepCats.hidden = true;
        stepSubs.hidden = false;
        back.hidden = false;
        stepSubs.querySelectorAll('.sc-subs').forEach(function (el) {
            el.hidden = el.getAttribute('data-cat-id') !== catId;
        });
    }

    function abrir(id, texto) {
        form.setAttribute('action', baseAction + '/' + id);
        asunto.textContent = texto;
        verCategorias();
        modal.classList.add('show');
        modal.setAttribute('aria-hidden', 'false');
    }

    function cerrar() {
        modal.classList.remove('show');
        modal.setAttribute('aria-hidden', 'true');
    }

    function enviar(valor) {
        if (enviando) return;
        enviando = true;
        input.value = valor;
        form.submit();
    }

    document.querySelectorAll('.sc-card').forEach(function (card) {
        card.addEventListener('click', function () {
            abrir(card.getAttribute('data-id'), card.getAttribute('data-asunto'));
        });
    });

    stepCats.addEventListener('click', function (e) {
        var btn = e.target.closest('.sc-option');
        if (!btn) return;
        var catId = btn.getAttribute('data-cat-id');
        if (btn.getAttribute('data-tiene-subs') === 'true') {
            verSubcategorias(catId, btn.getAttribute('data-cat-nombre'));
        } else {
            enviar(catId);
        }
    });

    stepSubs.addEventListener('click', function (e) {
        var btn = e.target.closest('.sc-option');
        if (!btn) return;
        var catId = btn.getAttribute('data-cat-id');
        var subId = btn.getAttribute('data-sub-id');
        enviar(subId ? catId + ':' + subId : catId);
    });

    back.addEventListener('click', verCategorias);
    document.getElementById('scClose').addEventListener('click', cerrar);
    modal.addEventListener('click', function (e) { if (e.target === modal) cerrar(); });
    document.addEventListener('keydown', function (e) { if (e.key === 'Escape') cerrar(); });
});
