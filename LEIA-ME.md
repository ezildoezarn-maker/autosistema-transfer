# Autosistema Transfer
Recebe pedidos do bot (GET /fone/{telefone}/proximo), executa *162# no SIM escolhido e avisa o bot (/finalizado ou /falha).
Resultado incerto => NÃO avisa o bot (o bot alerta o admin aos 3 min).
Primeiro use o TESTE com "Ensaio" ligado.
