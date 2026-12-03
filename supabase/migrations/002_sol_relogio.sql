-- Relógio da Sol: chama a função a cada 10 minutos (pg_cron + pg_net)
select cron.schedule('sol-ciclo', '*/10 * * * *', $$
  select net.http_post(
    url := 'https://arsnelcgtsvxwkunvvoy.supabase.co/functions/v1/sol/cron/tick',
    body := '{}'::jsonb,
    headers := jsonb_build_object('Content-Type','application/json','x-cron-secret',(select value#>>'{}' from sol.settings where key='cron_secret')),
    timeout_milliseconds := 10000)
$$);
